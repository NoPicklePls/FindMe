package org.findme.service;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.ScanResult;
import org.findme.scanner.FileChanges;
import org.findme.scanner.ScanService;
import org.findme.search.SearchService;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** 用户文件库只保存授权和检索记录，不创建、移动或删除来源中的文件。 */
public final class LocalLibrary implements AutoCloseable {
    public record Source(long id, String name, ScanSource config, boolean paused, boolean online, int count, Instant updated) {
    }

    public record Refresh(int count, int skipped, List<ScanResult.Failure> failures,
                   int added, int modified, int removed, int indexed, boolean rebuilt) {
        public Refresh {
            failures = List.copyOf(failures);
        }
    }

    private final ScanRepository repository;
    private final Path storage;
    private final Set<Long> refreshing = ConcurrentHashMap.newKeySet();
    private final Map<Long, List<ScanResult.Failure>> unfinished = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public LocalLibrary(Path database) throws IOException, SQLException {
        repository = new ScanRepository(database);
        storage = database.toAbsolutePath().normalize().getParent().toRealPath();
    }

    public ScanRepository repository() {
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

    static boolean isOnline(Path root) {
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

    public long add(String name, ScanSource config) throws IOException, SQLException {
        name = checkedName(name, config);
        Path root = config.root();
        if (root.startsWith(storage) || storage.startsWith(root)) {
            throw new IllegalArgumentException("来源与 FindMe 的数据库目录不能相互包含");
        }
        ScanService.checkRoot(root);
        return repository.saveProfile(0, name, config, false);
    }

    long edit(long id, String name, ScanSource config) throws SQLException {
        long saved = repository.saveProfile(id, checkedName(name, config), config, profile(id).paused());
        if (saved != id) unfinished.remove(id);
        return saved;
    }

    long pause(long id, boolean paused) throws SQLException {
        var profile = profile(id);
        long saved = repository.saveProfile(id, profile.name(), profile.config(), paused);
        if (saved != id) unfinished.remove(id);
        return saved;
    }

    void remove(long id) throws SQLException {
        repository.revoke(id);
        unfinished.remove(id);
    }

    private void requireActive(long id) throws SQLException {
        if (closed || Thread.currentThread().isInterrupted() || !repository.versions().containsKey(id)) {
            throw new CancellationException("刷新已取消或授权已变更");
        }
    }

    public Refresh refresh(long id, Consumer<String> progress) throws IOException, SQLException {
        return update(id, Set.of(), false, progress);
    }

    /** 空通知表示核对整个目录。先在独立版本准备好正文，再一次性发布对应的文件变化。 */
    Refresh update(long id, Set<Path> notices, boolean force, Consumer<String> progress)
            throws IOException, SQLException {
        if (!refreshing.add(id)) throw new IllegalStateException("来源正在刷新");
        try {
            var profile = profile(id);
            if (profile.paused()) throw new IllegalArgumentException("来源已暂停");
            if (!repository.markUpdated(id, null)) throw new CancellationException("授权已变更");
            progress.accept(notices.isEmpty() ? "正在扫描文件" : "正在检查变化");
            var config = profile.config();
            requireActive(id);
            ScanService.checkRoot(config.root());
            var next = repository.prepareSnapshot(id);
            try {
                var previous = next.previous().orElse(null);
                var search = new SearchService(repository);
                boolean content = config.level() == AccessLevel.CONTENT
                        || config.directoryLevels().containsValue(AccessLevel.CONTENT);
                // 旧格式、缺失的索引或重启后无法定位的失败项，需要一次完整重建。
                boolean rebuild = force || previous == null
                        || (profile.updated() == null && !unfinished.containsKey(id))
                        || (content && !search.reusable(previous));
                var previousFailures = unfinished.getOrDefault(id, List.of());
                var changes = FileChanges.collect(config, repository.files(id), notices, previousFailures, rebuild,
                        count -> progress.accept("已扫描 " + count + " 个文件"));
                var failures = new ArrayList<>(changes.failures());
                int indexed = 0;
                // 上次失败的路径可能已经消失。此时没有旧索引行可删，仍需发布复查结果以更新工作区。
                boolean retried = !previousFailures.isEmpty()
                        && !new HashSet<>(changes.failures()).containsAll(previousFailures);
                if (rebuild || retried || !changes.changed().isEmpty() || !changes.removed().isEmpty()) {
                    if (content) {
                        progress.accept(rebuild ? "正在建立正文索引" : "正在更新正文索引");
                        requireActive(id);
                        var index = search.prepareUpdate(next, rebuild ? null : previous, config,
                                changes.changed(), changes.removed());
                        failures.addAll(index.failures());
                        indexed = index.indexed();
                    }
                    // 设备在扫描期间断开时保留上次成功的记录。
                    ScanService.checkRoot(config.root());
                    requireActive(id);
                    var checked = rebuild || notices.isEmpty() ? Set.of(config.root()) : notices;
                    if (!repository.publish(next, changes.changed(), changes.removed(), checked, changes.failures())) {
                        throw new CancellationException("刷新期间授权或索引版本已变更");
                    }
                } else if (!next.isCurrent()) {
                    throw new CancellationException("刷新期间索引版本已变更");
                }

                if (Thread.currentThread().isInterrupted()
                        || !repository.markUpdated(id, failures.isEmpty() ? Instant.now() : null)) {
                    throw new CancellationException("刷新已取消或授权已变更");
                }
                if (failures.isEmpty()) unfinished.remove(id);
                else unfinished.put(id, List.copyOf(failures));
                return new Refresh(changes.total(), changes.skipped(), failures, changes.added(),
                        changes.modified(), changes.removed().size(), indexed, rebuild);
            } finally {
                next.cleanupIfObsolete();
            }
        } finally {
            refreshing.remove(id);
        }
    }

    @Override
    public void close() {
        closed = true;
        unfinished.clear();
    }
}
