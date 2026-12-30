package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.Origin;
import org.findme.workspace.FileClassifier;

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

/** 虚拟工作区用来源和相对路径关联文件。文件属性沿用当前索引，所有操作都不写入原文件。 */
public final class WorkspaceStore {
    public record Workspace(long id, String name) {}

    private static final String MISSING = "工作区已不存在，请重新选择";
    static final String STALE = "文件或分类已变更，请刷新后重新选择";
    private final ScanRepository repository;
    private final FileClassifier classifier;
    private java.util.function.BiConsumer<Long, FileMetadata> afterAdd;

    public WorkspaceStore onAdded(java.util.function.BiConsumer<Long, FileMetadata> listener) {
        afterAdd = listener;
        return this;
    }

    public WorkspaceStore(ScanRepository repository) {
        this(repository, null);
    }

    /** 只在显式配置归类器时启用加入后的自动归类，默认完全离线。 */
    public WorkspaceStore(ScanRepository repository, FileClassifier classifier) {
        this.repository = repository;
        this.classifier = classifier;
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
        WorkspaceCatalog.initialize(sql);
        FilingStore.initialize(sql);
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

    /** 仅为本轮已授权的候选路径取整理信息，不逐区重复访问磁盘。 */
    public Map<Path, Set<String>> searchLabels(Set<Path> candidates) throws SQLException {
        var labels = new java.util.HashMap<Path, Set<String>>();
        if (candidates.isEmpty()) return labels;
        return repository.transaction((db, unused) -> {
            try (var sql = db.createStatement(); var rows = sql.executeQuery("""
                    SELECT s.root, f.path, w.name, c.name, p.name, t.name
                    FROM workspace_files f JOIN sources s ON s.id=f.source_id
                    JOIN workspaces w ON w.id=f.workspace_id
                    LEFT JOIN categories c ON c.id=f.category_id
                    LEFT JOIN categories p ON p.id=c.parent_id
                    LEFT JOIN file_tags ft ON ft.workspace_id=f.workspace_id
                        AND ft.source_id=f.source_id AND ft.path=f.path
                    LEFT JOIN tags t ON t.id=ft.tag_id
                    """)) {
                while (rows.next()) {
                    var path = Path.of(rows.getString(1)).resolve(rows.getString(2));
                    if (!candidates.contains(path)) continue;
                    var values = labels.computeIfAbsent(path, k -> new java.util.TreeSet<>());
                    for (int i = 3; i <= 6; i++) {
                        String name = rows.getString(i);
                        if (name != null) values.add((i == 3 ? "工作区" : i == 6 ? "标签" : "分类") + " · " + name);
                    }
                }
            }
            return labels;
        });
    }

    public Workspace create(String name) throws SQLException {
        return create(name, "");
    }

    public Workspace create(String name, String instructions) throws SQLException {
        return repository.transaction((connection, unused) -> create(connection, name, instructions));
    }

    private Workspace create(Connection connection, String name, String instructions) throws SQLException {
        String value = checkedName(connection, 0, name);
        try (var insert = connection.prepareStatement("INSERT INTO workspaces(name) VALUES (?) RETURNING id")) {
            insert.setString(1, value);
            try (var row = insert.executeQuery()) {
                row.next();
                long id = row.getLong(1);
                FilingStore.save(connection, id, new FilingStore.Settings(instructions, true, true));
                return new Workspace(id, value);
            }
        }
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

    static void requireWorkspace(Connection connection, long id) throws SQLException {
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
        var batch = writeBatch(id, null, List.of(file), Map.of(entry.getKey(), entry.getValue()),
                Map.of(file, entry.getKey()), 0);
        if (batch.stale() != 0) throw new IllegalArgumentException(STALE);
        return batch.added() == 1;
    }

    public record Batch(long space, String token, int added, int duplicates, int stale) {}

    /** 先在事务外复核原件，再一次写入所有有效关联。新建时全失效则回滚工作区。 */
    public Batch addBatch(long id, String newName, List<FileMetadata> files) throws SQLException {
        var sources = repository.sources();
        var seen = new HashSet<Path>();
        var valid = new java.util.LinkedHashMap<FileMetadata, Long>();
        for (var file : files) {
            if (!seen.add(file.path())) continue;
            if (!file.path().isAbsolute() || !file.path().equals(file.path().normalize())) continue;
            for (var source : sources.entrySet()) {
                if (AccessPolicy.forFile(source.getValue(), file.path()) == AccessLevel.NONE) continue;
                if (isCurrent(source.getValue(), file)) valid.put(file, source.getKey());
                break;
            }
        }
        return writeBatch(id, newName, files, sources, valid, files.size() - seen.size());
    }

    private Batch writeBatch(long id, String newName, List<FileMetadata> files, Map<Long, ScanSource> sources,
                             Map<FileMetadata, Long> valid, int repeated) throws SQLException {
        var inserted = new ArrayList<FileMetadata>();
        var result = repository.transaction((db, unused) -> {
            long space = newName == null ? id : create(db, newName, "").id();
            requireWorkspace(db, space);
            String token = java.util.UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            int duplicates = repeated;
            try (var sql = db.prepareStatement("""
                    INSERT INTO workspace_files(workspace_id, source_id, path, revision, added_at, batch_id)
                    VALUES (?,?,?,hex(randomblob(16)),?,?) ON CONFLICT DO NOTHING
                    """)) {
                for (var entry : valid.entrySet()) {
                    var file = entry.getKey();
                    long source = entry.getValue();
                    if (!repository.isIndexed(db, source, file)) continue;
                    sql.setLong(1, space);
                    sql.setLong(2, source);
                    sql.setString(3, sources.get(source).root().relativize(file.path()).toString());
                    sql.setLong(4, now);
                    sql.setString(5, token);
                    if (sql.executeUpdate() == 1) inserted.add(file);
                    else duplicates++;
                }
            }
            if (newName != null && inserted.isEmpty()) throw new IllegalArgumentException("没有仍可加入的文件，请重新选择");
            return new Batch(space, token, inserted.size(), duplicates, files.size() - duplicates - inserted.size());
        });
        for (var file : inserted) notifyAdded(result.space(), file);
        return result;
    }

    /** 批次标识只随新关联生成，删除后同路径重加不会被旧撤销误删。 */
    public int undo(Batch batch) throws SQLException {
        return repository.transaction((db, unused) -> {
            try (var sql = db.prepareStatement("DELETE FROM workspace_files WHERE workspace_id=? AND batch_id=?")) {
                sql.setLong(1, batch.space());
                sql.setString(2, batch.token());
                return sql.executeUpdate();
            }
        });
    }

    private void notifyAdded(long id, FileMetadata file) {
        if (classifier != null) new ClassificationService(repository, classifier).classify(id, file);
        if (afterAdd != null) afterAdd.accept(id, file);
    }

    public boolean remove(long id, FileMetadata file) throws SQLException {
        return changeLink(id, file, "DELETE FROM workspace_files");
    }

    public void star(Item item) throws SQLException {
        if (!changeLink(item.workspaceId(), item.file(),
                "UPDATE workspace_files SET starred=" + (item.starred() ? 0 : 1))) throw new IllegalArgumentException(STALE);
    }

    public void opened(long id, FileMetadata file) throws SQLException {
        changeLink(id, file, "UPDATE workspace_files SET opened_at=" + System.currentTimeMillis());
    }

    Map.Entry<Long, ScanSource> sourceOf(FileMetadata file) throws SQLException {
        var path = file.path();
        if (!path.isAbsolute() || !path.equals(path.normalize())) throw new IllegalArgumentException(STALE);
        return repository.sources().entrySet().stream()
                .filter(entry -> AccessPolicy.forFile(entry.getValue(), path) != AccessLevel.NONE)
                .findFirst().orElseThrow(() -> new IllegalArgumentException(STALE));
    }

    private boolean changeLink(long id, FileMetadata file, String change) throws SQLException {
        var entry = sourceOf(file);
        return repository.transaction((connection, unused) -> {
            requireWorkspace(connection, id);
            // 磁盘检查和用户点击期间可能换了来源或文件。检查和写关联共用同一事务。
            if (!repository.isIndexed(connection, entry.getKey(), file)) throw new IllegalArgumentException(STALE);
            String sql = change + " WHERE workspace_id = ? AND source_id = ? AND path = ?";
            try (var statement = connection.prepareStatement(sql)) {
                statement.setLong(1, id);
                statement.setLong(2, entry.getKey());
                statement.setString(3, entry.getValue().root().relativize(file.path()).toString());
                return statement.executeUpdate() == 1;
            }
        });
    }

    private record Member(long sourceId, Item item) {}

    private static Set<Long> tagIds(String text) {
        if (text == null) return Set.of();
        var ids = new HashSet<Long>();
        for (String id : text.split(",")) ids.add(Long.parseLong(id));
        return Set.copyOf(ids);
    }

    public List<FileMetadata> files(long id) throws SQLException {
        return items(id, null).stream().map(Item::file).toList();
    }

    // 加入后归类只查这一条关联，避免每加一份文件就遍历整个工作区。
    List<Item> items(long id, FileMetadata target) throws SQLException {
        var versions = repository.versions();
        var sources = repository.sources();
        var entry = target == null ? null : sourceOf(target);
        var members = repository.transaction((connection, unused) -> {
            requireWorkspace(connection, id);
            var result = new ArrayList<Member>();
            try (var sql = connection.prepareStatement("""
                    SELECT f.*, w.category_id, w.origin, w.revision, w.starred, w.opened_at, w.added_at,
                        (SELECT group_concat(tag_id) FROM file_tags t WHERE t.workspace_id=w.workspace_id
                         AND t.source_id=w.source_id AND t.path=w.path) AS tags
                    FROM workspace_files w JOIN indexed_files f
                    ON f.source_id = w.source_id AND f.path = w.path WHERE w.workspace_id = ?
                    """ + (entry == null ? "" : " AND w.source_id=? AND w.path=?"))) {
                sql.setLong(1, id);
                if (entry != null) {
                    sql.setLong(2, entry.getKey());
                    sql.setString(3, entry.getValue().root().relativize(target.path()).toString());
                }
                try (var rows = sql.executeQuery()) {
                    while (rows.next()) {
                        long sourceId = rows.getLong("source_id");
                        var source = sources.get(sourceId);
                        if (source == null || !versions.containsKey(sourceId)) continue;
                        var path = source.root().resolve(rows.getString("path")).normalize();
                        if (AccessPolicy.forFile(source, path) == AccessLevel.NONE) continue;
                        var file = FileMetadata.of(path, rows.getLong("size_bytes"),
                                Instant.parse(rows.getString("created_at")), Instant.parse(rows.getString("modified_at")));
                        result.add(new Member(sourceId, new Item(id, file, rows.getLong("category_id"),
                                Origin.valueOf(rows.getString("origin")), tagIds(rows.getString("tags")),
                                rows.getString("revision"), rows.getBoolean("starred"),
                                rows.getLong("opened_at"), rows.getLong("added_at"))));
                    }
                }
            }
            return result;
        });
        // 磁盘复查不占用数据库事务。离线、链接和过期文件暂时隐藏，之后再核对授权版本。
        members.removeIf(member -> !isCurrent(sources.get(member.sourceId()), member.item().file()));
        var current = repository.versions();
        return members.stream()
                .filter(member -> versions.get(member.sourceId()).equals(current.get(member.sourceId())))
                .map(Member::item)
                .sorted(Comparator.comparing(Item::file,
                        Comparator.comparing(FileMetadata::lastModifiedTime).reversed().thenComparing(FileMetadata::path)))
                .toList();
    }

    static boolean isCurrent(ScanSource source, FileMetadata file) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("操作已取消");
        try {
            return file.equals(FileMetadataReader.read(source, file.path()));
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    record Link(long workspaceId, String path, long categoryId, String origin, Set<Long> tags,
                boolean starred, long opened, long added) {}

    static List<Link> links(Connection connection, long sourceId) throws SQLException {
        var links = new ArrayList<Link>();
        try (var sql = connection.prepareStatement("""
                SELECT workspace_id,path,category_id,origin,starred,opened_at,added_at,
                    (SELECT group_concat(tag_id) FROM file_tags t WHERE t.workspace_id=w.workspace_id
                    AND t.source_id=w.source_id AND t.path=w.path) FROM workspace_files w WHERE source_id=?
                """)) {
            sql.setLong(1, sourceId);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) links.add(new Link(rows.getLong(1), rows.getString(2), rows.getLong(3),
                        rows.getString(4), tagIds(rows.getString(8)), rows.getBoolean(5), rows.getLong(6), rows.getLong(7)));
            }
        }
        return links;
    }

    static void restore(Connection connection, long id, ScanSource source, List<Link> links) throws SQLException {
        if (links.isEmpty()) return;
        try (var sql = connection.prepareStatement(
                """
                INSERT INTO workspace_files(workspace_id, source_id, path, category_id, origin, revision, starred, opened_at, added_at)
                VALUES (?,?,?,NULLIF(?,0),?,hex(randomblob(16)),?,?,?)
                """)) {
            for (var link : links) {
                // 暂停时没有可见记录。恢复时按新规则只保留仍获授权的路径。
                if (source.level() != AccessLevel.NONE
                        && AccessPolicy.forFile(source, source.root().resolve(link.path())) == AccessLevel.NONE) continue;
                sql.setLong(1, link.workspaceId());
                sql.setLong(2, id);
                sql.setString(3, link.path());
                sql.setLong(4, link.categoryId());
                sql.setString(5, link.origin());
                sql.setBoolean(6, link.starred());
                sql.setLong(7, link.opened());
                sql.setLong(8, link.added());
                sql.executeUpdate();
                WorkspaceCatalog.writeTags(connection, link.workspaceId(), id, link.path(), link.tags());
            }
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
