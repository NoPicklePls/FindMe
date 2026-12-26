package org.findme.desktop;

import javafx.application.Platform;
import javafx.concurrent.Task;
import org.findme.access.ScanSource;
import org.findme.desktop.LocalLibrary.Refresh;
import org.findme.desktop.LocalLibrary.Source;
import org.findme.model.ScanResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** 来源变更排队执行，扫描另用工作线程，避免大目录阻塞撤销操作。 */
final class SourceController implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SourceController.class);
    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private final ExecutorService scans = Executors.newFixedThreadPool(2);
    private final Map<Long, Task<Refresh>> running = new HashMap<>();
    private final Map<Long, String> status = new HashMap<>();
    private final Map<Long, List<ScanResult.Failure>> issues = new HashMap<>();
    private final Runnable onCatalog, onProgress;
    private final Path database;
    private volatile LocalLibrary library;
    private List<Source> sources = List.of();
    private String problem = "";
    private boolean closed;

    SourceController(Path database, Runnable onCatalog, Runnable onProgress) {
        this.database = database;
        this.onCatalog = onCatalog;
        this.onProgress = onProgress;
    }

    List<Source> sources() { return sources; }
    LocalLibrary library() { return library; }
    String problem() { return problem; }
    String status(long id) { return status.getOrDefault(id, ""); }
    boolean refreshing(long id) { return running.containsKey(id); }
    int busyCount() { return running.size(); }
    List<ScanResult.Failure> issues(long id) { return issues.getOrDefault(id, List.of()); }

    void load() {
        command(() -> -1L, id -> {}, error -> {
            problem = error;
            onCatalog.run();
        });
    }

    private void command(Callable<Long> change, LongConsumer done, Consumer<String> failed) {
        if (closed) return;
        commands.execute(() -> {
            try {
                if (library == null) library = new LocalLibrary(database);
                long id = change.call();
                var rows = library.sources();
                Platform.runLater(() -> {
                    if (closed) return;
                    sources = rows;
                    problem = "";
                    done.accept(id);
                    onCatalog.run();
                });
            } catch (Exception e) {
                String message = explain(e);
                Platform.runLater(() -> {
                    if (!closed) failed.accept(message);
                });
            }
        });
    }

    void save(Source before, String name, ScanSource config, Runnable done, Consumer<String> failed) {
        changeSource(before, () -> before == null ? library.add(name, config)
                : library.edit(before.id(), name, config), done, failed);
    }

    void pause(Source source, Runnable done, Consumer<String> failed) {
        changeSource(source, () -> library.pause(source.id(), !source.paused()), done, failed);
    }

    void remove(Source source, Runnable done, Consumer<String> failed) {
        changeSource(source, () -> {
            library.remove(source.id());
            return -1L;
        }, done, failed);
    }

    // 改名不影响索引。权限发生变化时，旧编号的异步回调不得重新显示结果。
    private void changeSource(Source before, Callable<Long> action, Runnable done, Consumer<String> failed) {
        command(action, id -> {
            if (before != null && before.id() != id) {
                var old = running.remove(before.id());
                if (old != null) old.cancel();
                status.remove(before.id());
                issues.remove(before.id());
            }
            done.run();
            if (before == null || id != before.id()) {
                sources.stream().filter(source -> source.id() == id).findFirst().ifPresent(this::refresh);
            }
        }, failed);
    }

    void refresh(Source source) {
        long id = source.id();
        if (closed || source.paused() || running.containsKey(id)) return;
        var task = new Task<Refresh>() {
            @Override
            protected Refresh call() throws Exception {
                return library.refresh(id, this::updateMessage);
            }
        };
        running.put(id, task);
        status.put(id, "等待扫描…");
        issues.remove(id);
        task.messageProperty().addListener((o, old, message) -> {
            if (running.get(id) != task) return;
            status.put(id, message);
            onProgress.run();
        });
        task.setOnSucceeded(e -> {
            if (!running.remove(id, task)) return;
            var report = task.getValue();
            String summary = report.failures().isEmpty() ? "已更新" : "部分完成";
            if (report.skipped() > 0) summary += " · 跳过 " + report.skipped() + " 项";
            status.put(id, summary);
            issues.put(id, report.failures());
            load();
        });
        task.setOnFailed(e -> {
            if (!running.remove(id, task)) return;
            status.put(id, "刷新失败");
            issues.put(id, List.of(new ScanResult.Failure(source.config().root(), explain(task.getException()))));
            load();
        });
        scans.execute(task);
        onProgress.run();
    }

    private static String explain(Throwable e) {
        if (e instanceof ExecutionException && e.getCause() != null) e = e.getCause();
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
        closed = true;
        running.values().forEach(task -> task.cancel(true));
        scans.shutdownNow();
        commands.execute(() -> {
            scans.close();
            if (library != null) library.close();
        });
        commands.shutdown();
    }
}
