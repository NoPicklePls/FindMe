package org.findme.desktop;

import javafx.application.Platform;
import javafx.concurrent.Task;
import org.findme.access.ScanSource;
import org.findme.desktop.LocalLibrary.Refresh;
import org.findme.desktop.LocalLibrary.Source;
import org.findme.model.ScanResult;
import org.findme.scanner.SourceWatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 来源变更排队执行，扫描另用工作线程，避免大目录阻塞撤销操作。 */
final class SourceController implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SourceController.class);
    private final ScheduledExecutorService commands = Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService scans = Executors.newFixedThreadPool(2);
    private final Map<Long, Task<Refresh>> running = new HashMap<>();
    private final Map<Long, String> status = new HashMap<>();
    private final Map<Long, List<ScanResult.Failure>> issues = new HashMap<>();
    private final Map<Long, Set<Path>> pending = new HashMap<>();
    private final Map<Long, String> warnings = new HashMap<>();
    private final Map<Long, String> details = new HashMap<>();
    private final Set<Long> watching = new HashSet<>();
    private Runnable onCatalog = () -> {};
    private Runnable onProgress = () -> {};
    private final Path database;
    private volatile LocalLibrary library;
    private volatile List<Source> sources = List.of();
    private volatile SourceWatcher watcher;
    private String problem = "";
    private boolean closed;
    private boolean loaded;

    SourceController(Path database) {
        this.database = database;
    }

    void start() {
        load();
        // 离线磁盘无法主动报到。每 5 秒只检查根目录的可用性。
        commands.scheduleWithFixedDelay(this::probe, 5, 5, TimeUnit.SECONDS);
        commands.scheduleWithFixedDelay(() -> Platform.runLater(this::retryWatch), 30, 30, TimeUnit.SECONDS);
    }

    void observe(Runnable onCatalog, Runnable onProgress) {
        this.onCatalog = onCatalog;
        this.onProgress = onProgress;
        if (loaded) onCatalog.run();
    }

    List<Source> sources() { return sources; }
    LocalLibrary library() { return library; }
    String problem() { return problem; }
    String status(long id) { return status.getOrDefault(id, ""); }
    String warning(long id) { return warnings.getOrDefault(id, ""); }
    String detail(long id) { return details.getOrDefault(id, ""); }
    boolean watching(long id) { return watching.contains(id) && !warnings.containsKey(id); }
    boolean refreshing(long id) { return running.containsKey(id); }
    int busyCount() { return running.size(); }
    List<ScanResult.Failure> issues(long id) { return issues.getOrDefault(id, List.of()); }

    void load() {
        command(() -> {}, () -> {}, error -> {
            loaded = true;
            problem = error;
            onCatalog.run();
        });
    }

    @FunctionalInterface
    private interface Change {
        void apply() throws Exception;
    }

    private void command(Change change, Runnable done, Consumer<String> failed) {
        if (closed) return;
        commands.execute(() -> {
            boolean changed = false;
            try {
                if (library == null) library = new LocalLibrary(database);
                change.apply();
                changed = true;
                var rows = library.sources();
                if (watcher == null && rows.stream().anyMatch(Source::online)) openWatcher();
                Platform.runLater(() -> {
                    if (closed) return;
                    loaded = true;
                    problem = "";
                    synchronizeSources(rows);
                    done.run();
                    onCatalog.run();
                });
            } catch (Exception e) {
                String message = explain(e);
                boolean reloadFailed = changed;
                Platform.runLater(() -> {
                    if (closed) return;
                    if (reloadFailed) {
                        // 配置可能已经改变，不能继续展示旧权限下的结果。
                        synchronizeSources(List.of());
                        problem = message;
                        onCatalog.run();
                    }
                    failed.accept(message);
                });
            }
        });
    }

    void save(Source before, String name, ScanSource config, Runnable done, Consumer<String> failed) {
        command(() -> {
            if (before == null) library.add(name, config);
            else library.edit(before.id(), name, config);
        }, done, failed);
    }

    void pause(Source source, Runnable done, Consumer<String> failed) {
        command(() -> library.pause(source.id(), !source.paused()), done, failed);
    }

    void remove(Source source, Runnable done, Consumer<String> failed) {
        command(() -> library.remove(source.id()), done, failed);
    }

    private void openWatcher() {
        try {
            watcher = new SourceWatcher(
                    (id, paths) -> Platform.runLater(() -> changed(id, paths)),
                    (id, message) -> Platform.runLater(() -> warn(id, message)));
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            LOG.warn("文件监听不可用，将定期检查已授权的来源", e);
        }
    }

    private void probe() {
        for (var source : sources) {
            if (!source.paused() && source.online() != LocalLibrary.isOnline(source.config().root())) {
                Platform.runLater(this::load);
                return;
            }
        }
    }

    private void retryWatch() {
        if (closed) return;
        for (var source : sources) {
            if (source.online() && !watching(source.id())) refresh(source);
        }
    }

    // 授权编号变化时，先注销旧监听。单独改名沿用原编号，无需重新扫描。
    private void synchronizeSources(List<Source> rows) {
        var previous = sources;
        sources = rows;
        for (Source old : previous) {
            if (rows.stream().anyMatch(s -> s.id() == old.id() && s.online())) continue;
            long id = old.id();
            if (watcher != null) watcher.stop(id);
            var task = running.remove(id);
            if (task != null) task.cancel(true);
            watching.remove(id);
            pending.remove(id);
            status.remove(id);
            warnings.remove(id);
            issues.remove(id);
            details.remove(id);
        }
        for (var source : rows) {
            if (source.online() && previous.stream().noneMatch(s -> s.online() && s.id() == source.id())) {
                refresh(source);
            }
        }
    }

    private Source active(long id) {
        if (closed) return null;
        return sources.stream().filter(s -> s.id() == id && s.online()).findFirst().orElse(null);
    }

    private void warn(long id, String message) {
        if (active(id) == null) return;
        warnings.put(id, message);
        onCatalog.run();
    }

    private void changed(long id, Set<Path> paths) {
        var source = active(id);
        if (source == null) return;
        if (!running.containsKey(id)) {
            run(source, paths, false);
            return;
        }
        // 扫描期间收到的通知留到下一轮处理，避免覆盖掉较晚的保存。
        var queued = pending.computeIfAbsent(id, key -> new HashSet<>());
        Path root = source.config().root();
        if (queued.contains(root)) return;
        queued.removeAll(paths);
        queued.addAll(paths);
        if (queued.size() > 1024 || queued.contains(root)) {
            queued.clear();
            queued.add(root);
        }
    }

    void refresh(Source source) {
        run(source, Set.of(), false);
    }

    void rebuild(Source source) {
        run(source, Set.of(), true);
    }

    private void run(Source source, Set<Path> paths, boolean force) {
        long id = source.id();
        if (closed || source.paused() || running.containsKey(id)) return;
        boolean register = !watching(id) && source.online()
                && (paths.isEmpty() || paths.contains(source.config().root()));
        if (register) warnings.remove(id);
        var task = new Task<Refresh>() {
            @Override
            protected Refresh call() throws Exception {
                if (register) {
                    updateMessage("正在连接文件夹");
                    try {
                        if (watcher == null) throw new IOException("系统无法启动文件监听");
                        watcher.watch(id, source.config());
                        if (isCancelled()) watcher.stop(id);
                        else Platform.runLater(() -> {
                            if (active(id) != null) watching.add(id);
                        });
                    } catch (IOException | RuntimeException e) {
                        Platform.runLater(() -> warn(id, "监听暂不可用，将定期检查"));
                    }
                }
                if (isCancelled()) throw new InterruptedException();
                return library.update(id, paths, force, this::updateMessage);
            }
        };
        running.put(id, task);
        status.put(id, "等待检查…");
        issues.remove(id);
        task.messageProperty().addListener((o, old, message) -> {
            if (running.get(id) != task) return;
            status.put(id, message);
            onProgress.run();
        });
        task.setOnSucceeded(e -> {
            if (!running.remove(id, task) || closed) return;
            var report = task.getValue();
            status.put(id, report.failures().isEmpty() ? "已更新" : "部分完成");
            String summary = "新增 " + report.added() + "   ·   修改 " + report.modified()
                    + "   ·   移除 " + report.removed();
            if (report.skipped() > 0) summary += "   ·   跳过 " + report.skipped();
            details.put(id, summary);
            issues.put(id, report.failures());
            finish(id);
        });
        task.setOnFailed(e -> {
            if (!running.remove(id, task) || closed) return;
            status.put(id, "刷新失败");
            details.remove(id);
            issues.put(id, List.of(new ScanResult.Failure(source.config().root(), explain(task.getException()))));
            finish(id);
        });
        scans.execute(task);
        onProgress.run();
    }

    private void finish(long id) {
        var later = pending.remove(id);
        if (later != null) changed(id, Set.copyOf(later));
        load();
    }

    private static String explain(Throwable e) {
        if (e instanceof java.nio.file.AccessDeniedException) return "无法访问此目录，请检查读取权限";
        if (e instanceof java.nio.file.NoSuchFileException) return "文件夹不存在，请检查路径或重新连接设备";
        if (e instanceof java.nio.file.NotDirectoryException) return "请选择普通目录，不能选择链接或目录联接";
        if (e instanceof IllegalArgumentException || e instanceof java.io.IOException) {
            if (e.getMessage() != null) return e.getMessage();
        }
        LOG.warn("文件来源操作失败", e);
        return "操作失败，请检查目录权限或查看 logs/findme.log";
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        running.values().forEach(task -> task.cancel(true));
        running.clear();
        sources = List.of();
        scans.shutdownNow();
        commands.execute(() -> {
            if (watcher != null) watcher.close();
            scans.close();
            if (library != null) library.close();
        });
        commands.shutdown();
    }
}
