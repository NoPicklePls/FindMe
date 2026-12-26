package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;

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
import java.util.UUID;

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
        for (var entry : readSources(connection).entrySet()) {
            ScanSource previous = entry.getValue();
            if (adding && source.root().equals(previous.root())) {
                throw new IllegalArgumentException("此文件夹已添加");
            }
            if (previous.equals(source)) {
                return entry.getKey();
            }
            if (source.root().equals(previous.root())) {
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
        return id;
    }

    private boolean deleteSource(Connection connection, long id, List<Path> obsolete) throws SQLException {
        indexDirectory(connection, id).ifPresent(obsolete::add);
        try (var delete = connection.prepareStatement("DELETE FROM sources WHERE id = ?")) {
            delete.setLong(1, id);
            return delete.executeUpdate() == 1;
        }
    }

    /** 外键级联只清除该来源的规则及文件属性，磁盘原件不参与此操作。 */
    public boolean revoke(long id) throws SQLException {
        return transaction((connection, obsolete) -> deleteSource(connection, id, obsolete));
    }

    /** 本次扫描成功后整批替换。新结果为空时同步清空该来源的旧记录。 */
    public boolean replaceFiles(long id, List<FileMetadata> files) throws SQLException {
        return transaction((connection, obsolete) -> {
            ScanSource source = findSource(connection, id);
            if (source == null || source.level() == AccessLevel.NONE) {
                return false;
            }
            try (var delete = connection.prepareStatement("DELETE FROM indexed_files WHERE source_id = ?")) {
                delete.setLong(1, id);
                delete.executeUpdate();
            }
            try (var insert = connection.prepareStatement("""
                    INSERT INTO indexed_files(source_id, path, size_bytes, created_at, modified_at)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                for (FileMetadata file : files) {
                    if (AccessPolicy.forFile(source, file.path()) == AccessLevel.NONE) {
                        throw new IllegalArgumentException("文件超出授权范围");
                    }
                    insert.setLong(1, id);
                    insert.setString(2, source.root().relativize(file.path().normalize()).toString());
                    insert.setLong(3, file.sizeBytes());
                    insert.setString(4, file.creationTime().toString());
                    insert.setString(5, file.lastModifiedTime().toString());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            // 文件列表和索引版本一起生效。即使扫描为空，也不能复用上轮正文。
            indexDirectory(connection, id).ifPresent(obsolete::add);
            try (var update = connection.prepareStatement(
                    "INSERT OR REPLACE INTO snapshots(source_id, version) VALUES (?, ?)")) {
                update.setLong(1, id);
                update.setString(2, UUID.randomUUID().toString());
                update.executeUpdate();
            }
            return true;
        });
    }

    /** 每次成功扫描都有独立的索引目录。未扫描、已撤销的来源没有可用版本。 */
    public Optional<Snapshot> snapshot(long id) throws SQLException {
        try (var connection = open()) {
            return indexDirectory(connection, id).map(path -> new Snapshot(id, path));
        }
    }

    public final class Snapshot {
        private final long id;
        private final Path directory;

        private Snapshot(long id, Path directory) {
            this.id = id;
            this.directory = directory;
        }

        public Path directory() {
            return directory;
        }

        public boolean isCurrent() throws SQLException {
            try (var connection = open()) {
                return indexDirectory(connection, id).filter(directory::equals).isPresent();
            }
        }

        /** 持有旧快照的任务退出时，再尝试回收之前被占用的索引。 */
        public void cleanupIfObsolete() throws SQLException {
            if (!isCurrent()) {
                IndexFiles.discard(directory);
            }
        }

        public void checkDirectory() throws IOException {
            IndexFiles.checkDirectory(directory);
        }
    }

    private Optional<Path> indexDirectory(Connection connection, long id) throws SQLException {
        try (var query = connection.prepareStatement("SELECT version FROM snapshots WHERE source_id = ?")) {
            query.setLong(1, id);
            try (var row = query.executeQuery()) {
                if (!row.next()) {
                    return Optional.empty();
                }
                UUID version = UUID.fromString(row.getString(1));
                return Optional.of(file.resolveSibling(file.getFileName() + ".lucene-" + version));
            }
        }
    }

    public List<FileMetadata> files(long id) throws SQLException {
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
                    while (rows.next()) {
                        Path path = source.root().resolve(rows.getString("path")).normalize();
                        if (AccessPolicy.forFile(source, path) != AccessLevel.NONE) {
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
    private interface Change<T> {
        T apply(Connection connection, List<Path> obsolete) throws SQLException;
    }

    // 单个仓库串行写入。删除旧数据和保存新数据必须同时成功或同时回滚。
    private synchronized <T> T transaction(Change<T> change) throws SQLException {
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
