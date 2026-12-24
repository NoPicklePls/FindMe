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
import java.util.Properties;

/** SQLite 中的来源、授权规则和最近一次成功写入的文件属性。 */
public final class ScanRepository {
    private final String url;

    public ScanRepository(Path database) throws IOException, SQLException {
        Path file = database.toAbsolutePath().normalize();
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

    /** 相同配置沿用原编号。授权有变则换新编号，旧扫描任务不能写回新配置。 */
    public long saveSource(ScanSource source) throws SQLException {
        return transaction(connection -> {
            for (var entry : readSources(connection).entrySet()) {
                ScanSource previous = entry.getValue();
                if (previous.equals(source)) {
                    return entry.getKey();
                }
                if (source.root().equals(previous.root())) {
                    deleteSource(connection, entry.getKey());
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
        });
    }

    private boolean deleteSource(Connection connection, long id) throws SQLException {
        try (var delete = connection.prepareStatement("DELETE FROM sources WHERE id = ?")) {
            delete.setLong(1, id);
            return delete.executeUpdate() == 1;
        }
    }

    /** 外键级联只清除该来源的规则及文件属性，磁盘原件不参与此操作。 */
    public boolean revoke(long id) throws SQLException {
        return transaction(connection -> deleteSource(connection, id));
    }

    /** 本次扫描成功后整批替换。新结果为空时同步清空该来源的旧记录。 */
    public boolean replaceFiles(long id, List<FileMetadata> files) throws SQLException {
        return transaction(connection -> {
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
            return true;
        });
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
        T apply(Connection connection) throws SQLException;
    }

    // 单个仓库串行写入。删除旧数据和保存新数据必须同时成功或同时回滚。
    private synchronized <T> T transaction(Change<T> change) throws SQLException {
        try (var connection = open()) {
            connection.setAutoCommit(false);
            try {
                T result = change.apply(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        }
    }
}
