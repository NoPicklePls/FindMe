package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** SQLite 中的来源、授权规则和最近一次成功写入的文件属性。 */
public final class ScanRepository {
    private final String url;
    private final Path file;

    public ScanRepository(Path database) throws IOException, SQLException {
        file = database.toAbsolutePath().normalize();
        Files.createDirectories(file.getParent());
        url = "jdbc:sqlite:" + file;
        try (var connection = open(); var sql = connection.createStatement()) {
            sql.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS sources (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        root TEXT NOT NULL UNIQUE,
                        level TEXT NOT NULL,
                        skip_defaults INTEGER NOT NULL
                    )
                    """);
            sql.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS source_profiles (
                        source_id INTEGER PRIMARY KEY REFERENCES sources(id) ON DELETE CASCADE,
                        name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                        configured_level TEXT NOT NULL,
                        updated_at TEXT
                    )
                    """);
            sql.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS source_rules (
                        source_id INTEGER NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
                        path TEXT NOT NULL,
                        level TEXT NOT NULL,
                        PRIMARY KEY (source_id, path, level)
                    )
                    """);
            sql.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS indexed_files (
                        source_id INTEGER NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
                        path TEXT NOT NULL,
                        size_bytes INTEGER NOT NULL CHECK (size_bytes >= 0),
                        created_at TEXT NOT NULL,
                        modified_at TEXT NOT NULL,
                        PRIMARY KEY (source_id, path)
                    )
                    """);
            sql.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS snapshots (
                        source_id INTEGER PRIMARY KEY REFERENCES sources(id) ON DELETE CASCADE,
                        version TEXT NOT NULL UNIQUE
                    )
                    """);
            WorkspaceStore.initialize(sql);
            WorkspaceExporter.initialize(sql);
            ExportReview.initialize(sql);
        }
    }

    private Connection open() throws SQLException {
        // SQLite 的外键开关对每个连接单独生效。
        Properties options = new Properties();
        options.setProperty("foreign_keys", "true");
        return DriverManager.getConnection(url, options);
    }

    public Map<Long, ScanSource> sources() throws SQLException {
        try (var connection = open()) {
            return readSources(connection);
        }
    }

    /** 一条查询统一复核所有来源。旧版数据库中未重扫的来源仍能按文件名检索。 */
    public Map<Long, String> versions() throws SQLException {
        var versions = new HashMap<Long, String>();
        try (var connection = open(); var sql = connection.createStatement();
             var rows = sql.executeQuery("""
                     SELECT id, COALESCE(version, '') FROM sources
                     LEFT JOIN snapshots ON sources.id = snapshots.source_id
                     """)) {
            while (rows.next()) {
                versions.put(rows.getLong(1), rows.getString(2));
            }
        }
        return Map.copyOf(versions);
    }

    private Map<Long, ScanSource> readSources(Connection connection) throws SQLException {
        Map<Long, ScanSource> sources = new HashMap<>();
        try (var sql = connection.createStatement(); var rows = sql.executeQuery("SELECT * FROM sources")) {
            while (rows.next()) {
                sources.put(rows.getLong("id"), readSource(connection, rows));
            }
        }
        return Map.copyOf(sources);
    }

    private ScanSource findSource(Connection connection, long id) throws SQLException {
        try (var query = connection.prepareStatement("SELECT * FROM sources WHERE id = ?")) {
            query.setLong(1, id);
            try (var row = query.executeQuery()) {
                return row.next() ? readSource(connection, row) : null;
            }
        }
    }

    private ScanSource readSource(Connection connection, ResultSet row) throws SQLException {
        var levels = new HashMap<Path, AccessLevel>();
        var exclusions = new HashSet<Path>();
        try (var query = connection.prepareStatement("SELECT path, level FROM source_rules WHERE source_id = ?")) {
            query.setLong(1, row.getLong("id"));
            try (var rules = query.executeQuery()) {
                while (rules.next()) {
                    Path path = Path.of(rules.getString("path"));
                    AccessLevel level = AccessLevel.valueOf(rules.getString("level"));
                    if (level == AccessLevel.NONE) {
                        exclusions.add(path);
                    } else {
                        levels.put(path, level);
                    }
                }
            }
        }
        return new ScanSource(Path.of(row.getString("root")), AccessLevel.valueOf(row.getString("level")),
                levels, exclusions, row.getBoolean("skip_defaults"));
    }

    /** 暂停时 sources 中的实际权限为 NONE，单独保留恢复时要使用的权限。 */
    public record Profile(long id, String name, ScanSource config, boolean paused, int count, Instant updated) {
    }

    public List<Profile> profiles() throws SQLException {
        var profiles = new ArrayList<Profile>();
        try (var connection = open(); var query = connection.createStatement();
             var rows = query.executeQuery("""
                     SELECT s.*, p.name, p.configured_level, p.updated_at,
                            (SELECT COUNT(*) FROM indexed_files f WHERE f.source_id = s.id) AS file_count
                     FROM source_profiles p JOIN sources s ON p.source_id = s.id ORDER BY s.id
                     """)) {
            while (rows.next()) {
                var source = readSource(connection, rows);
                var config = withLevel(source, AccessLevel.valueOf(rows.getString("configured_level")));
                String updated = rows.getString("updated_at");
                profiles.add(new Profile(rows.getLong("id"), rows.getString("name"), config,
                        source.level() == AccessLevel.NONE, rows.getInt("file_count"),
                        updated == null ? null : Instant.parse(updated)));
            }
        }
        return List.copyOf(profiles);
    }

    private static ScanSource withLevel(ScanSource source, AccessLevel level) {
        return new ScanSource(source.root(), level, source.directoryLevels(),
                source.exclusions(), source.skipDefaultDirectories());
    }

    /** 配置与授权在同一事务提交。id 为 0 表示新增，不可借新增覆盖同一目录的旧权限。 */
    public long saveProfile(long id, String name, ScanSource config, boolean paused) throws SQLException {
        return transaction((connection, obsolete) -> {
            if (id != 0) {
                var existing = findSource(connection, id);
                if (existing == null || !config.root().equals(existing.root())) {
                    throw new IllegalArgumentException("来源已变更，请重新选择");
                }
            }
            try (var sql = connection.createStatement();
                 var rows = sql.executeQuery("SELECT source_id, name FROM source_profiles")) {
                while (rows.next()) {
                    if (id != rows.getLong("source_id") && name.equalsIgnoreCase(rows.getString("name"))) {
                        throw new IllegalArgumentException("来源名称已使用，请更换名称");
                    }
                }
            }
            var effective = paused ? withLevel(config, AccessLevel.NONE) : config;
            long saved = saveSource(connection, obsolete, effective, id == 0);
            try (var query = connection.prepareStatement("""
                    INSERT INTO source_profiles(source_id, name, configured_level) VALUES (?, ?, ?)
                    ON CONFLICT(source_id) DO UPDATE SET name=excluded.name, configured_level=excluded.configured_level
                    """)) {
                query.setLong(1, saved);
                query.setString(2, name);
                query.setString(3, config.level().name());
                query.executeUpdate();
            }
            return saved;
        });
    }

    /** 刷新开始时清空时间。扫描和正文索引完整结束后才重新设置。 */
    public boolean markUpdated(long id, Instant updated) throws SQLException {
        return transaction((connection, obsolete) -> {
            try (var query = connection.prepareStatement("UPDATE source_profiles SET updated_at=? WHERE source_id=?")) {
                query.setString(1, updated == null ? null : updated.toString());
                query.setLong(2, id);
                return query.executeUpdate() == 1;
            }
        });
    }

    /** 相同配置沿用原编号。授权有变则换新编号，旧扫描任务不能写回新配置。 */
    public long saveSource(ScanSource source) throws SQLException {
        return transaction((connection, obsolete) -> saveSource(connection, obsolete, source, false));
    }

    private long saveSource(Connection connection, List<Path> obsolete, ScanSource source, boolean adding)
            throws SQLException {
        List<WorkspaceStore.Link> links = List.of();
        boolean replacing = false;
        for (var entry : readSources(connection).entrySet()) {
            ScanSource previous = entry.getValue();
            if (adding && source.root().equals(previous.root())) {
                throw new IllegalArgumentException("此文件夹已添加");
            }
            if (previous.equals(source)) {
                return entry.getKey();
            }
            if (source.root().equals(previous.root())) {
                // 同一来源修改规则会换编号。仅在本次事务内保留工作区关联，撤销来源不走此分支。
                links = WorkspaceStore.links(connection, entry.getKey());
                ExportReview.stage(connection, entry.getKey());
                replacing = true;
                deleteSource(connection, entry.getKey(), obsolete);
            } else if (source.root().startsWith(previous.root()) || previous.root().startsWith(source.root())) {
                throw new IllegalArgumentException("来源不能相互包含，请在已有来源中设置子目录权限");
            }
        }

        long id;
        try (var insert = connection.prepareStatement(
                "INSERT INTO sources(root, level, skip_defaults) VALUES (?, ?, ?) RETURNING id")) {
            insert.setString(1, source.root().toString());
            insert.setString(2, source.level().name());
            insert.setBoolean(3, source.skipDefaultDirectories());
            try (var row = insert.executeQuery()) {
                row.next();
                id = row.getLong(1);
            }
        }
        try (var rule = connection.prepareStatement(
                "INSERT INTO source_rules(source_id, path, level) VALUES (?, ?, ?)")) {
            rule.setLong(1, id);
            for (var entry : source.directoryLevels().entrySet()) {
                rule.setString(2, entry.getKey().toString());
                rule.setString(3, entry.getValue().name());
                rule.addBatch();
            }
            for (Path path : source.exclusions()) {
                rule.setString(2, path.toString());
                rule.setString(3, AccessLevel.NONE.name());
                rule.addBatch();
            }
            rule.executeBatch();
        }
        WorkspaceStore.restore(connection, id, source, links);
        if (replacing) {
            // 暂停隐藏历史，仍按目录排除规则清理记录，不读取磁盘。
            ExportReview.restore(connection, id, source.level() == AccessLevel.NONE
                    ? withLevel(source, AccessLevel.METADATA) : source);
        }
        return id;
    }

    private boolean deleteSource(Connection connection, long id, List<Path> obsolete) throws SQLException {
        indexDirectory(connection, id).ifPresent(obsolete::add);
        try (var delete = connection.prepareStatement("DELETE FROM sources WHERE id = ?")) {
            delete.setLong(1, id);
            return delete.executeUpdate() == 1;
        }
    }

    /** 外键级联清除该来源的规则、文件属性与工作区关联，磁盘原件不参与此操作。 */
    public boolean revoke(long id) throws SQLException {
        return transaction((connection, obsolete) -> deleteSource(connection, id, obsolete));
    }

    /** 本次扫描成功后整批替换。新结果为空时同步清空该来源的旧记录。 */
    public boolean replaceFiles(long id, List<FileMetadata> files) throws SQLException {
        return replaceFiles(id, files, List.of());
    }

    public boolean replaceFiles(long id, List<FileMetadata> files, List<ScanResult.Failure> failures)
            throws SQLException {
        return transaction((connection, obsolete) -> {
            ScanSource source = findSource(connection, id);
            if (source == null || source.level() == AccessLevel.NONE) {
                return false;
            }
            try (var delete = connection.prepareStatement("DELETE FROM indexed_files WHERE source_id = ?")) {
                delete.setLong(1, id);
                delete.executeUpdate();
            }
            writeFiles(connection, id, source, files, false);
            WorkspaceStore.pruneMissing(connection, id, source.root(), Set.of(source.root()), failures);
            // 文件列表和索引版本一起生效。即使扫描为空，也不能复用上轮正文。
            switchVersion(connection, obsolete, id, UUID.randomUUID().toString());
            return true;
        });
    }

    private static String relativeFile(ScanSource source, Path path) {
        if (AccessPolicy.forFile(source, path) == AccessLevel.NONE) {
            throw new IllegalArgumentException("文件超出授权范围");
        }
        return source.root().relativize(path.normalize()).toString();
    }

    private void writeFiles(Connection connection, long id, ScanSource source, List<FileMetadata> files,
                            boolean incremental) throws SQLException {
        String sql = """
                INSERT INTO indexed_files(source_id, path, size_bytes, created_at, modified_at)
                VALUES (?, ?, ?, ?, ?)
                """;
        if (incremental) {
            sql += """
                    ON CONFLICT(source_id, path) DO UPDATE SET size_bytes=excluded.size_bytes,
                        created_at=excluded.created_at, modified_at=excluded.modified_at
                    """;
        }
        try (var insert = connection.prepareStatement(sql)) {
            for (FileMetadata item : files) {
                insert.setLong(1, id);
                insert.setString(2, relativeFile(source, item.path()));
                insert.setLong(3, item.sizeBytes());
                insert.setString(4, item.creationTime().toString());
                insert.setString(5, item.lastModifiedTime().toString());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private void switchVersion(Connection connection, List<Path> obsolete, long id, String version)
            throws SQLException {
        indexDirectory(connection, id).ifPresent(obsolete::add);
        try (var update = connection.prepareStatement(
                "INSERT OR REPLACE INTO snapshots(source_id, version) VALUES (?, ?)")) {
            update.setLong(1, id);
            update.setString(2, version);
            update.executeUpdate();
        }
    }

    /** 先记住当前版本。新索引在独立目录构建，查询仍使用上一个已发布版本。 */
    public Snapshot prepareSnapshot(long id) throws SQLException {
        try (var connection = open()) {
            String base = activeVersion(connection, id);
            if (base == null) throw new CancellationException("来源已暂停或授权已变更");
            return new Snapshot(id, UUID.randomUUID().toString(), base);
        }
    }

    /** 按绝对路径删除和更新记录，与切换索引版本一起提交。相同基线只能发布一次。 */
    public boolean publish(Snapshot next, List<FileMetadata> changed, Set<Path> removed)
            throws SQLException {
        return publish(next, changed, removed, removed, List.of());
    }

    /** checked 是实际扫描的范围。索引可以移除暂时无法读取的文件，工作区仍为其保留关联。 */
    public synchronized boolean publish(Snapshot next, List<FileMetadata> changed, Set<Path> removed,
                                        Set<Path> checked, List<ScanResult.Failure> failures) throws SQLException {
        if (!next.pendingFor(this)) return false;
        boolean published = transaction((connection, obsolete) -> {
            long id = next.id;
            if (!next.base.equals(activeVersion(connection, id))) return false;
            ScanSource source = findSource(connection, id);
            try (var delete = connection.prepareStatement(
                    "DELETE FROM indexed_files WHERE source_id = ? AND path = ?")) {
                for (Path path : removed) {
                    delete.setLong(1, id);
                    delete.setString(2, relativeFile(source, path));
                    delete.addBatch();
                }
                delete.executeBatch();
            }
            writeFiles(connection, id, source, changed, true);
            WorkspaceStore.pruneMissing(connection, id, source.root(), checked, failures);
            switchVersion(connection, obsolete, id, next.version);
            return true;
        });
        if (published) next.pending = false;
        return published;
    }

    /** 每次成功扫描都有独立的索引目录。未扫描、已撤销的来源没有可用版本。 */
    public Optional<Snapshot> snapshot(long id) throws SQLException {
        try (var connection = open()) {
            return publishedSnapshot(id, activeVersion(connection, id));
        }
    }

    private Optional<Snapshot> publishedSnapshot(long id, String version) {
        return version == null || version.isEmpty()
                ? Optional.empty() : Optional.of(new Snapshot(id, version, null));
    }

    public final class Snapshot {
        private final long id;
        private final String version;
        private final String base;
        private final Path directory;
        private volatile boolean pending;

        private Snapshot(long id, String version, String base) {
            this.id = id;
            this.version = version;
            this.base = base;
            pending = base != null;
            directory = file.resolveSibling(file.getFileName() + ".lucene-" + UUID.fromString(version));
        }

        /** 只有本仓库尚未提交的候选版本可以写入新索引。 */
        public boolean pendingFor(ScanRepository repository) {
            return pending && ScanRepository.this == repository;
        }

        public long id() {
            return id;
        }

        public Optional<Snapshot> previous() {
            return publishedSnapshot(id, base);
        }

        public Path directory() {
            return directory;
        }

        public boolean isCurrent() throws SQLException {
            try (var connection = open()) {
                String active = activeVersion(connection, id);
                return version.equals(active) || (pending && base.equals(active));
            }
        }

        /** 在任务的 finally 中调用。未发布的版本也要回收，且不能与发布操作交错。 */
        public void cleanupIfObsolete() throws SQLException {
            synchronized (ScanRepository.this) {
                pending = false;
                if (!isCurrent()) IndexFiles.discard(directory);
            }
        }

        public void checkDirectory() throws IOException {
            IndexFiles.checkDirectory(directory);
        }
    }

    private Optional<Path> indexDirectory(Connection connection, long id) throws SQLException {
        return publishedSnapshot(id, activeVersion(connection, id)).map(Snapshot::directory);
    }

    /** null 表示来源失效，空字符串表示已授权但还没有首次扫描结果。 */
    String activeVersion(Connection connection, long id) throws SQLException {
        try (var query = connection.prepareStatement("""
                SELECT COALESCE(version, '') FROM sources
                LEFT JOIN snapshots ON sources.id = snapshots.source_id
                WHERE id = ? AND level <> 'NONE'
                """)) {
            query.setLong(1, id);
            try (var row = query.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    /** 单项操作按联合主键核对当前记录，不载入整个来源的文件列表。 */
    public boolean isIndexed(long id, FileMetadata file) throws SQLException {
        try (var connection = open()) {
            return isIndexed(connection, id, file);
        }
    }

    boolean isIndexed(Connection connection, long id, FileMetadata file) throws SQLException {
        var source = findSource(connection, id);
        if (source == null || AccessPolicy.forFile(source, file.path()) == AccessLevel.NONE) {
            return false;
        }
        try (var query = connection.prepareStatement("""
                SELECT 1 FROM indexed_files WHERE source_id = ? AND path = ?
                    AND size_bytes = ? AND created_at = ? AND modified_at = ?
                """)) {
            query.setLong(1, id);
            query.setString(2, relativeFile(source, file.path()));
            query.setLong(3, file.sizeBytes());
            query.setString(4, file.creationTime().toString());
            query.setString(5, file.lastModifiedTime().toString());
            try (var row = query.executeQuery()) {
                return row.next();
            }
        }
    }

    public List<FileMetadata> files(long id) throws SQLException {
        return files(id, name -> true, () -> false);
    }

    /** 先检查授权和文件名，再为命中项还原时间、大小等信息。 */
    public List<FileMetadata> files(long id, Predicate<String> matchesName, BooleanSupplier cancelled)
            throws SQLException {
        try (var connection = open()) {
            ScanSource source = findSource(connection, id);
            if (source == null || source.level() == AccessLevel.NONE) {
                return List.of();
            }
            List<FileMetadata> files = new ArrayList<>();
            try (var query = connection.prepareStatement(
                    "SELECT * FROM indexed_files WHERE source_id = ? ORDER BY path")) {
                query.setLong(1, id);
                try (var rows = query.executeQuery()) {
                    int count = 0;
                    while (rows.next()) {
                        if (count++ % 128 == 0 && (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean())) {
                            throw new CancellationException("查询已取消");
                        }
                        Path path = source.root().resolve(rows.getString("path")).normalize();
                        if (AccessPolicy.forFile(source, path) != AccessLevel.NONE
                                && matchesName.test(path.getFileName().toString())) {
                            files.add(FileMetadata.of(path, rows.getLong("size_bytes"),
                                    Instant.parse(rows.getString("created_at")),
                                    Instant.parse(rows.getString("modified_at"))));
                        }
                    }
                }
            }
            return List.copyOf(files);
        }
    }

    @FunctionalInterface
    interface Change<T> {
        T apply(Connection connection, List<Path> obsolete) throws SQLException;
    }

    // 单个仓库串行写入。删除旧数据和保存新数据必须同时成功或同时回滚。
    synchronized <T> T transaction(Change<T> change) throws SQLException {
        List<Path> obsolete = new ArrayList<>();
        T result;
        try (var connection = open()) {
            connection.setAutoCommit(false);
            try {
                result = change.apply(connection, obsolete);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        }
        // 只有提交成功才可删除旧索引，回滚时旧版本仍然可查。
        obsolete.forEach(IndexFiles::discard);
        return result;
    }
}
