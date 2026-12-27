package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;
import org.findme.scanner.FileMetadataReader;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

/** 虚拟工作区只保存来源和相对路径。文件属性沿用当前索引，所有操作都不写入原文件。 */
public final class WorkspaceStore {
    public record Workspace(long id, String name) {}

    private static final String MISSING = "工作区已不存在，请重新选择";
    private static final String STALE = "文件或来源已变更，请刷新后重新选择";
    private final ScanRepository repository;

    public WorkspaceStore(ScanRepository repository) {
        this.repository = repository;
    }

    static void initialize(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS workspaces (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL COLLATE NOCASE UNIQUE
                )
                """);
        // 不直接引用 indexed_files。全量重建会先清空该表，暂停时也没有文件索引。
        sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS workspace_files (
                    workspace_id INTEGER NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                    source_id INTEGER NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
                    path TEXT NOT NULL,
                    PRIMARY KEY (workspace_id, source_id, path)
                )
                """);
        sql.executeUpdate("CREATE INDEX IF NOT EXISTS workspace_source ON workspace_files(source_id)");
    }

    public List<Workspace> list() throws SQLException {
        return repository.transaction((connection, unused) -> {
            var spaces = new ArrayList<Workspace>();
            try (var sql = connection.createStatement();
                 var rows = sql.executeQuery("SELECT id, name FROM workspaces ORDER BY id")) {
                while (rows.next()) spaces.add(new Workspace(rows.getLong(1), rows.getString(2)));
            }
            return List.copyOf(spaces);
        });
    }

    public Workspace create(String name) throws SQLException {
        return repository.transaction((connection, unused) -> {
            String value = checkedName(connection, 0, name);
            try (var insert = connection.prepareStatement("INSERT INTO workspaces(name) VALUES (?) RETURNING id")) {
                insert.setString(1, value);
                try (var row = insert.executeQuery()) {
                    row.next();
                    return new Workspace(row.getLong(1), value);
                }
            }
        });
    }

    public void rename(long id, String name) throws SQLException {
        repository.transaction((connection, unused) -> {
            try (var update = connection.prepareStatement("UPDATE workspaces SET name = ? WHERE id = ?")) {
                update.setString(1, checkedName(connection, id, name));
                update.setLong(2, id);
                if (update.executeUpdate() == 0) throw new IllegalArgumentException(MISSING);
            }
            return null;
        });
    }

    public void delete(long id) throws SQLException {
        repository.transaction((connection, unused) -> {
            try (var delete = connection.prepareStatement("DELETE FROM workspaces WHERE id = ?")) {
                delete.setLong(1, id);
                if (delete.executeUpdate() == 0) throw new IllegalArgumentException(MISSING);
            }
            return null;
        });
    }

    private static String checkedName(Connection connection, long id, String name) throws SQLException {
        String value = name == null ? "" : name.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 40
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请输入 1 至 40 个字符的工作区名称，不能含控制字符");
        }
        try (var sql = connection.createStatement(); var rows = sql.executeQuery("SELECT id, name FROM workspaces")) {
            while (rows.next()) {
                if (rows.getLong(1) != id && value.equalsIgnoreCase(rows.getString(2))) {
                    throw new IllegalArgumentException("已有同名工作区，请更换名称");
                }
            }
        }
        return value;
    }

    private static void requireWorkspace(Connection connection, long id) throws SQLException {
        try (var sql = connection.prepareStatement("SELECT 1 FROM workspaces WHERE id = ?")) {
            sql.setLong(1, id);
            try (var row = sql.executeQuery()) {
                if (!row.next()) throw new IllegalArgumentException(MISSING);
            }
        }
    }

    /** 文件已在该工作区时返回 false。同一份文件可以加入多个工作区。 */
    public boolean add(long id, FileMetadata file) throws SQLException, IOException {
        var entry = sourceOf(file);
        if (!isCurrent(entry.getValue(), file)) throw new IOException(STALE);
        return changeLink(id, file, entry, true);
    }

    public boolean remove(long id, FileMetadata file) throws SQLException {
        return changeLink(id, file, sourceOf(file), false);
    }

    private Map.Entry<Long, ScanSource> sourceOf(FileMetadata file) throws SQLException {
        var path = file.path();
        if (!path.isAbsolute() || !path.equals(path.normalize())) throw new IllegalArgumentException(STALE);
        return repository.sources().entrySet().stream()
                .filter(entry -> AccessPolicy.forFile(entry.getValue(), path) != AccessLevel.NONE)
                .findFirst().orElseThrow(() -> new IllegalArgumentException(STALE));
    }

    private boolean changeLink(long id, FileMetadata file, Map.Entry<Long, ScanSource> entry, boolean add)
            throws SQLException {
        return repository.transaction((connection, unused) -> {
            requireWorkspace(connection, id);
            // 磁盘检查和用户点击期间可能换了来源或文件。检查和写关联共用同一事务。
            if (!repository.isIndexed(connection, entry.getKey(), file)) throw new IllegalArgumentException(STALE);
            String sql = add
                    ? "INSERT INTO workspace_files(workspace_id, source_id, path) VALUES (?, ?, ?) ON CONFLICT DO NOTHING"
                    : "DELETE FROM workspace_files WHERE workspace_id = ? AND source_id = ? AND path = ?";
            try (var statement = connection.prepareStatement(sql)) {
                statement.setLong(1, id);
                statement.setLong(2, entry.getKey());
                statement.setString(3, entry.getValue().root().relativize(file.path()).toString());
                return statement.executeUpdate() == 1;
            }
        });
    }

    private record Member(long sourceId, FileMetadata file) {}

    public List<FileMetadata> files(long id) throws SQLException {
        var versions = repository.versions();
        var sources = repository.sources();
        var members = repository.transaction((connection, unused) -> {
            requireWorkspace(connection, id);
            var result = new ArrayList<Member>();
            try (var sql = connection.prepareStatement("""
                    SELECT f.* FROM workspace_files w JOIN indexed_files f
                    ON f.source_id = w.source_id AND f.path = w.path WHERE w.workspace_id = ?
                    """)) {
                sql.setLong(1, id);
                try (var rows = sql.executeQuery()) {
                    while (rows.next()) {
                        long sourceId = rows.getLong("source_id");
                        var source = sources.get(sourceId);
                        if (source == null || !versions.containsKey(sourceId)) continue;
                        var path = source.root().resolve(rows.getString("path")).normalize();
                        if (AccessPolicy.forFile(source, path) == AccessLevel.NONE) continue;
                        var file = FileMetadata.of(path, rows.getLong("size_bytes"),
                                Instant.parse(rows.getString("created_at")), Instant.parse(rows.getString("modified_at")));
                        result.add(new Member(sourceId, file));
                    }
                }
            }
            return result;
        });
        // 磁盘复查不占用数据库事务。离线、链接和过期文件暂时隐藏，之后再核对授权版本。
        members.removeIf(member -> !isCurrent(sources.get(member.sourceId()), member.file()));
        var current = repository.versions();
        return members.stream()
                .filter(member -> versions.get(member.sourceId()).equals(current.get(member.sourceId())))
                .map(Member::file)
                .sorted(Comparator.comparing(FileMetadata::lastModifiedTime).reversed().thenComparing(FileMetadata::path))
                .toList();
    }

    private static boolean isCurrent(ScanSource source, FileMetadata file) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("操作已取消");
        try {
            return file.equals(FileMetadataReader.read(source, file.path()));
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    record Link(long workspaceId, String path) {}

    static List<Link> links(Connection connection, long sourceId) throws SQLException {
        var links = new ArrayList<Link>();
        try (var sql = connection.prepareStatement("SELECT workspace_id, path FROM workspace_files WHERE source_id = ?")) {
            sql.setLong(1, sourceId);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) links.add(new Link(rows.getLong(1), rows.getString(2)));
            }
        }
        return links;
    }

    static void restore(Connection connection, long id, ScanSource source, List<Link> links) throws SQLException {
        if (links.isEmpty()) return;
        try (var sql = connection.prepareStatement(
                "INSERT INTO workspace_files(workspace_id, source_id, path) VALUES (?, ?, ?)")) {
            for (var link : links) {
                // 暂停时没有可见记录。恢复时按新规则只保留仍获授权的路径。
                if (source.level() != AccessLevel.NONE
                        && AccessPolicy.forFile(source, source.root().resolve(link.path())) == AccessLevel.NONE) continue;
                sql.setLong(1, link.workspaceId());
                sql.setLong(2, id);
                sql.setString(3, link.path());
                sql.addBatch();
            }
            sql.executeBatch();
        }
    }

    /** 只解绑已成功核对且新索引中不存在的路径。未扫描或无法访问的分支留待下轮核对。 */
    static void pruneMissing(Connection connection, long sourceId, Path root, Set<Path> checked,
                             List<ScanResult.Failure> failures) throws SQLException {
        if (checked.isEmpty()) return;
        var failed = new HashSet<Path>();
        for (var failure : failures) failed.add(failure.path());
        try (var sql = connection.prepareStatement("""
                SELECT DISTINCT path FROM workspace_files WHERE source_id = ? AND NOT EXISTS (
                    SELECT 1 FROM indexed_files f
                    WHERE f.source_id = workspace_files.source_id AND f.path = workspace_files.path
                )
                """);
             var delete = connection.prepareStatement("DELETE FROM workspace_files WHERE source_id = ? AND path = ?")) {
            sql.setLong(1, sourceId);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) {
                    String relative = rows.getString(1);
                    Path path = root.resolve(relative);
                    if (!covered(checked, path) || covered(failed, path)) continue;
                    delete.setLong(1, sourceId);
                    delete.setString(2, relative);
                    delete.addBatch();
                }
            }
            delete.executeBatch();
        }
    }

    private static boolean covered(Set<Path> paths, Path path) {
        for (Path current = path; current != null; current = current.getParent()) {
            if (paths.contains(current)) return true;
        }
        return false;
    }
}
