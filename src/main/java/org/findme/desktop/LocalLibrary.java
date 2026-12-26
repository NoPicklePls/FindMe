package org.findme.desktop;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.ScanResult;
import org.findme.scanner.ScanService;
import org.findme.search.SearchService;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/** 用户文件库只保存授权和检索记录，不创建、移动或删除来源中的文件。 */
final class LocalLibrary implements AutoCloseable {
    record Source(long id, String name, ScanSource config, boolean paused, boolean online, int count, Instant updated) {
    }

    record Refresh(int count, int skipped, List<ScanResult.Failure> failures) {
        Refresh {
            failures = List.copyOf(failures);
        }
    }

    private final ScanRepository repository;
    private final ScanService scanner;
    private final Path storage;
    private final Set<Long> refreshing = ConcurrentHashMap.newKeySet();

    LocalLibrary(Path database) throws IOException, SQLException {
        repository = new ScanRepository(database);
        storage = database.toAbsolutePath().normalize().getParent().toRealPath();
        scanner = new ScanService(repository);
    }

    ScanRepository repository() {
        return repository;
    }

    List<Source> sources() throws SQLException {
        var sources = new ArrayList<Source>();
        for (var profile : repository.profiles()) {
            boolean online = !profile.paused() && isOnline(profile.config().root());
            sources.add(new Source(profile.id(), profile.name(), profile.config(), profile.paused(),
                    online, profile.count(), profile.updated()));
        }
        return List.copyOf(sources);
    }

    private static boolean isOnline(Path root) {
        try {
            ScanService.checkRoot(root);
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    private ScanRepository.Profile profile(long id) throws SQLException {
        return repository.profiles().stream().filter(item -> item.id() == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("来源不存在或授权已变更"));
    }

    private static String checkedName(String name, ScanSource config) {
        if (name == null || name.isBlank() || name.contains("/") || name.contains("\\")) {
            throw new IllegalArgumentException("请输入不含路径分隔符的来源名称");
        }
        if ("全部位置".equals(name.strip())) {
            throw new IllegalArgumentException("“全部位置”已用于筛选，请换一个来源名称");
        }
        if (config.level() == AccessLevel.NONE) {
            throw new IllegalArgumentException("请选择仅文件信息或文件信息及正文");
        }
        return name.strip();
    }

    long add(String name, ScanSource config) throws IOException, SQLException {
        name = checkedName(name, config);
        Path root = config.root();
        if (root.startsWith(storage) || storage.startsWith(root)) {
            throw new IllegalArgumentException("来源与 FindMe 的数据库目录不能相互包含");
        }
        ScanService.checkRoot(root);
        return scanner.saveProfile(0, name, config, false);
    }

    long edit(long id, String name, ScanSource config) throws SQLException {
        return scanner.saveProfile(id, checkedName(name, config), config, profile(id).paused());
    }

    long pause(long id, boolean paused) throws SQLException {
        var profile = profile(id);
        return scanner.saveProfile(id, profile.name(), profile.config(), paused);
    }

    void remove(long id) throws SQLException {
        scanner.revoke(id);
    }

    private void requireActive(long id) throws SQLException {
        if (Thread.currentThread().isInterrupted() || !repository.versions().containsKey(id)) {
            throw new CancellationException("刷新已取消或授权已变更");
        }
    }

    /** 由界面后台任务调用。扫描完才切换文件列表，正文失败时仍能查文件名。 */
    Refresh refresh(long id, Consumer<String> progress)
            throws IOException, SQLException, InterruptedException, ExecutionException {
        if (!refreshing.add(id)) throw new IllegalStateException("来源正在刷新");
        try {
            var profile = profile(id);
            if (profile.paused()) throw new IllegalArgumentException("来源已暂停");
            if (!repository.markUpdated(id, null)) throw new CancellationException("授权已变更");
            progress.accept("正在扫描文件");
            var config = profile.config();
            requireActive(id);
            ScanService.checkRoot(config.root());
            var task = scanner.refresh(id, count -> progress.accept("已扫描 " + count + " 个文件"));
            ScanService.Summary scan;
            try {
                scan = task.get();
            } catch (InterruptedException e) {
                task.cancel(true);
                throw e;
            }

            var failures = new ArrayList<>(scan.failures());
            if (config.level() == AccessLevel.CONTENT || config.directoryLevels().containsValue(AccessLevel.CONTENT)) {
                progress.accept("已扫描 " + scan.indexed() + " 个文件，正在建立正文索引");
                requireActive(id);
                var index = new SearchService(repository).rebuild(id);
                failures.addAll(index.failures());
            }
            if (Thread.currentThread().isInterrupted()
                    || !repository.markUpdated(id, failures.isEmpty() ? Instant.now() : null)) {
                throw new CancellationException("刷新已取消或授权已变更");
            }
            return new Refresh(scan.indexed(), scan.skipped(), failures);
        } finally {
            refreshing.remove(id);
        }
    }

    @Override
    public void close() {
        scanner.close();
    }
}
