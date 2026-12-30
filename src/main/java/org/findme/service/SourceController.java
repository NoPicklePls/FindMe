package org.findme.service;

import org.findme.access.ScanSource;
import org.findme.model.ScanResult;
import org.findme.scanner.SourceWatcher;
import org.findme.service.LocalLibrary.Refresh;
import org.findme.service.LocalLibrary.Source;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** 来源变更排队执行，扫描另用工作线程，避免大目录阻塞撤销操作。 */
public final class SourceController implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SourceController.class);
    private final ScheduledExecutorService commands = Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService scans = Executors.newFixedThreadPool(2);
    private final Map<Long, FutureTask<Refresh>> running = new HashMap<>();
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

    private final Executor dispatch;

    /** dispatch 与调用来源管理方法的线程一致，按顺序处理监听和扫描回调。 */
    public SourceController(Path database, Executor dispatch) {
        this.dispatch = dispatch;
        this.database = database;
    }

    public void start() {
        load();
        // 离线磁盘无法主动报到。每 5 秒只检查根目录的可用性。
        commands.scheduleWithFixedDelay(this::probe, 5, 5, TimeUnit.SECONDS);
        commands.scheduleWithFixedDelay(() -> dispatch.execute(this::retryWatch), 30, 30, TimeUnit.SECONDS);
    }

    public void observe(Runnable onCatalog, Runnable onProgress) {
        this.onCatalog = onCatalog;
        this.onProgress = onProgress;
        if (loaded) onCatalog.run();
    }

    public List<Source> sources() { return sources; }
    LocalLibrary library() { return library; }
    public String problem() { return problem; }
    public String status(long id) { return status.getOrDefault(id, ""); }
    public String warning(long id) { return warnings.getOrDefault(id, ""); }
    public String detail(long id) { return details.getOrDefault(id, ""); }
    public boolean watching(long id) { return watching.contains(id) && !warnings.containsKey(id); }
    public boolean refreshing(long id) { return running.containsKey(id); }
    public int busyCount() { return running.size(); }
    public List<ScanResult.Failure> issues(long id) { return issues.getOrDefault(id, List.of()); }

    public void load() {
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
                dispatch.execute(() -> {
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
                dispatch.execute(() -> {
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

    public void save(Source before, String name, ScanSource config, Runnable done, Consumer<String> failed) {
        command(() -> {
            if (before == null) library.add(name, config);
            else library.edit(before.id(), name, config);
        }, done, failed);
    }

    public void pause(Source source, Runnable done, Consumer<String> failed) {
        command(() -> library.pause(source.id(), !source.paused()), done, failed);
    }

    public void remove(Source source, Runnable done, Consumer<String> failed) {
        command(() -> library.remove(source.id()), done, failed);
    }

    private void openWatcher() {
        try {
            watcher = new SourceWatcher(
                    (id, paths) -> dispatch.execute(() -> changed(id, paths)),
                    (id, message) -> dispatch.execute(() -> warn(id, message)));
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            LOG.warn("文件监听不可用，将定期检查已授权的来源", e);
        }
    }

    private void probe() {
        for (var source : sources) {
            if (!source.paused() && source.online() != LocalLibrary.isOnline(source.config().root())) {
                dispatch.execute(this::load);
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

    public void refresh(Source source) {
        run(source, Set.of(), false);
    }

    public void rebuild(Source source) {
        run(source, Set.of(), true);
    }

    private void run(Source source, Set<Path> paths, boolean force) {
        long id = source.id();
        if (closed || source.paused() || running.containsKey(id)) return;
        boolean register = !watching(id) && source.online()
                && (paths.isEmpty() || paths.contains(source.config().root()));
        if (register) warnings.remove(id);
        // 合并工作线程的进度通知，避免大型目录让事件队列积压。
        var latest = new AtomicReference<String>();
        Consumer<String> progress = text -> {
            if (latest.getAndSet(text) != null) return;
            dispatch.execute(() -> {
                var message = latest.getAndSet(null);
                if (active(id) == null || !running.containsKey(id)) return;
                status.put(id, message);
                onProgress.run();
            });
        };
        var task = new FutureTask<Refresh>(() -> {
            if (register) register(source, progress);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            return library.update(id, paths, force, progress);
        }) {
            @Override protected void done() {
                if (!isCancelled()) dispatch.execute(() -> complete(source, this));
            }
        };
        running.put(id, task);
        status.put(id, "等待检查…");
        issues.remove(id);
        scans.execute(task);
        onProgress.run();
    }

    private void register(Source source, Consumer<String> progress) {
        long id = source.id();
        progress.accept("正在连接文件夹");
        try {
            if (watcher == null) throw new IOException("系统无法启动文件监听");
            watcher.watch(id, source.config());
            if (Thread.currentThread().isInterrupted()) watcher.stop(id);
            else dispatch.execute(() -> {
                if (active(id) != null) watching.add(id);
            });
        } catch (IOException | RuntimeException e) {
            dispatch.execute(() -> warn(id, "监听暂不可用，将定期检查"));
        }
    }

    private void complete(Source source, FutureTask<Refresh> task) {
        long id = source.id();
        if (!running.remove(id, task) || closed) return;
        try {
            var report = task.get();
            status.put(id, report.failures().isEmpty() ? "已更新" : "部分完成");
            String summary = "新增 " + report.added() + "   ·   修改 " + report.modified()
                    + "   ·   移除 " + report.removed();
            if (report.skipped() > 0) summary += "   ·   跳过 " + report.skipped();
            details.put(id, summary);
            issues.put(id, report.failures());
        } catch (ExecutionException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            status.put(id, "刷新失败");
            details.remove(id);
            issues.put(id, List.of(new ScanResult.Failure(source.config().root(),
                    explain(e instanceof ExecutionException ? e.getCause() : e))));
        }
        finish(id);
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
