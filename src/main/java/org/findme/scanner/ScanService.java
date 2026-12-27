package org.findme.scanner;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.function.IntConsumer;

/** 管理来源和后台扫描。每个来源同时最多有一个任务。 */
public final class ScanService implements AutoCloseable {
    // 任务只返回统计和错误明细。显示文件列表时重新查询当前有效的授权编号。
    public record Summary(int indexed, int skipped, List<ScanResult.Failure> failures) {
    }

    @FunctionalInterface
    interface Scanner {
        ScanResult scan(ScanSource source) throws IOException;
    }

    @FunctionalInterface
    private interface ProgressScanner {
        ScanResult scan(ScanSource source, IntConsumer progress) throws IOException;
    }

    private final ScanRepository repository;
    private final ProgressScanner scanner;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Map<Long, Job> jobs = new HashMap<>();

    public ScanService(ScanRepository repository) {
        this.repository = repository;
        this.scanner = DirectoryScanner::scan;
    }

    // 测试可在扫描和写入之间暂停任务，稳定复现撤销时序。
    ScanService(ScanRepository repository, Scanner scanner) {
        this.repository = repository;
        this.scanner = (source, progress) -> scanner.scan(source);
    }

    public synchronized long saveSource(ScanSource source) throws SQLException {
        return cancelObsolete(repository.saveSource(source));
    }

    public synchronized long saveProfile(long id, String name, ScanSource config, boolean paused) throws SQLException {
        return cancelObsolete(repository.saveProfile(id, name, config, paused));
    }

    /** 添加与检查在线状态时复用遍历器的链接检查，不进入任何子目录。 */
    public static void checkRoot(Path root) throws IOException {
        FileMetadataReader.checkDirectoryChain(root);
        if (!root.equals(root.toRealPath()) || !Files.isReadable(root)) {
            throw new IOException("请选择可读取的原始目录");
        }
    }

    private long cancelObsolete(long id) throws SQLException {
        if (!jobs.isEmpty()) {
            var active = repository.sources().keySet();
            for (long previous : List.copyOf(jobs.keySet())) {
                if (!active.contains(previous)) {
                    cancel(previous);
                }
            }
        }
        return id;
    }

    public Future<Summary> refresh(long id) throws SQLException {
        return refresh(id, count -> {});
    }

    public synchronized Future<Summary> refresh(long id, IntConsumer progress) throws SQLException {
        ScanSource source = repository.sources().get(id);
        if (source == null || source.level() == AccessLevel.NONE) {
            throw new IllegalArgumentException("来源不存在或已停用");
        }
        Job previous = jobs.get(id);
        if (previous != null && !previous.task.isDone()) {
            return previous.task;
        }
        Job job = new Job(id, source, progress);
        workers.execute(job.task);
        jobs.put(id, job);
        return job.task;
    }

    private final class Job {
        private final FutureTask<Summary> task;

        Job(long id, ScanSource source, IntConsumer progress) {
            task = new FutureTask<>(() -> run(id, source, progress));
        }

        private Summary run(long id, ScanSource source, IntConsumer progress) throws IOException, SQLException {
            ScanResult result = scanner.scan(source, progress);
            // 扫描可以并行，核对任务与写入期间不能切换到另一个任务。
            synchronized (ScanService.this) {
                if (jobs.get(id) != this || task.isCancelled()) {
                    throw new CancellationException("任务已失效");
                }
                if (!repository.replaceFiles(id, result.files(), result.failures())) {
                    throw new CancellationException("授权已失效");
                }
            }
            return new Summary(result.files().size(), result.skipped().size(), result.failures());
        }
    }

    public synchronized List<FileMetadata> files(long id) throws SQLException {
        return repository.files(id);
    }

    public synchronized boolean revoke(long id) throws SQLException {
        boolean removed = repository.revoke(id);
        cancel(id);
        return removed;
    }

    private void cancel(long id) {
        Job job = jobs.remove(id);
        if (job != null) {
            job.task.cancel(true);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            workers.shutdown();
            for (Job job : jobs.values()) {
                job.task.cancel(true);
            }
            jobs.clear();
        }
        // 在锁外等待线程结束，避免与写入前的任务核对相互等待。
        workers.close();
    }
}
