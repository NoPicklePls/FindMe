package org.findme.storage;

import org.findme.model.FileMetadata;
import org.findme.workspace.FileClassifier.Category;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.findme.storage.WorkspaceStore.*;

/** 每条工作区关联有一个可空的分类、多个标签。编号 0 表示未分类、无父级或全局范围。 */
public final class WorkspaceCatalog {
    public enum Origin { PENDING, MANUAL, AUTO }
    public record Tag(long id, long workspaceId, String name, boolean content) {
        public Tag(long id, long workspaceId, String name) { this(id, workspaceId, name, false); }
        public boolean global() { return workspaceId == 0; }
    }
    public record Item(long workspaceId, FileMetadata file, long categoryId, Origin origin,
                       Set<Long> tags, String revision, boolean starred, long openedAt, long addedAt) {
        public Item(long workspaceId, FileMetadata file, long categoryId, Origin origin,
                    Set<Long> tags, String revision) {
            this(workspaceId, file, categoryId, origin, tags, revision, false, 0, 0);
        }
        public Item { tags = Set.copyOf(tags); }
    }
    public record View(List<Category> categories, List<Tag> tags, List<Item> items) {
        public View {
            categories = List.copyOf(categories);
            tags = List.copyOf(tags);
            items = List.copyOf(items);
        }
    }

    private final ScanRepository repository;
    private final WorkspaceStore store;

    public WorkspaceCatalog(ScanRepository repository) {
        this.repository = repository;
        this.store = new WorkspaceStore(repository);
    }

    static void initialize(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS categories (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    workspace_id INTEGER NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                    parent_id INTEGER REFERENCES categories(id) ON DELETE CASCADE,
                    name TEXT NOT NULL COLLATE NOCASE
                )
                """);
        sql.executeUpdate("""
                CREATE UNIQUE INDEX IF NOT EXISTS category_names
                ON categories(workspace_id, IFNULL(parent_id,0), name)
                """);
        sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS tags (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    workspace_id INTEGER REFERENCES workspaces(id) ON DELETE CASCADE,
                    name TEXT NOT NULL COLLATE NOCASE
                )
                """);
        sql.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS tag_names ON tags(IFNULL(workspace_id,0), name)");
        // 兼容 3.3 已有的工作区。每次重新加入、换来源或改分类都得到新的修订标记。
        var columns = new HashSet<String>();
        try (var rows = sql.executeQuery("PRAGMA table_info(workspace_files)")) {
            while (rows.next()) columns.add(rows.getString("name"));
        }
        if (!columns.contains("category_id")) {
            sql.executeUpdate("ALTER TABLE workspace_files ADD COLUMN category_id INTEGER REFERENCES categories(id) ON DELETE SET NULL");
        }
        if (!columns.contains("origin")) {
            sql.executeUpdate("ALTER TABLE workspace_files ADD COLUMN origin TEXT NOT NULL DEFAULT 'PENDING'");
        }
        if (!columns.contains("revision")) {
            sql.executeUpdate("ALTER TABLE workspace_files ADD COLUMN revision TEXT");
        }
        sql.executeUpdate("UPDATE workspace_files SET revision=hex(randomblob(16)) WHERE revision IS NULL");
        for (String column : List.of("starred", "opened_at", "added_at")) {
            if (!columns.contains(column)) sql.executeUpdate("ALTER TABLE workspace_files ADD COLUMN "
                    + column + " INTEGER NOT NULL DEFAULT 0");
        }
        if (!columns.contains("batch_id")) sql.executeUpdate("ALTER TABLE workspace_files ADD COLUMN batch_id TEXT");
        sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS file_tags (
                    workspace_id INTEGER NOT NULL, source_id INTEGER NOT NULL, path TEXT NOT NULL,
                    tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
                    PRIMARY KEY(workspace_id, source_id, path, tag_id),
                    FOREIGN KEY(workspace_id, source_id, path)
                        REFERENCES workspace_files(workspace_id, source_id, path) ON DELETE CASCADE
                )
                """);
    }

    static List<Category> categories(Connection db, long space) throws SQLException {
        List<Category> result = new ArrayList<>();
        try (var sql = db.prepareStatement("""
                SELECT id, parent_id, name FROM categories WHERE workspace_id=?
                ORDER BY IFNULL(parent_id,id), id
                """)) {
            sql.setLong(1, space);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) result.add(new Category(rows.getLong(1), rows.getLong(2), rows.getString(3)));
            }
        }
        return List.copyOf(result);
    }

    private static List<Tag> tags(Connection db, long space) throws SQLException {
        List<Tag> result = new ArrayList<>();
        try (var sql = db.prepareStatement("""
                SELECT id, workspace_id, name, id IN (SELECT tag FROM filing_tags) FROM tags
                WHERE workspace_id=? OR workspace_id IS NULL
                ORDER BY workspace_id, id
                """)) {
            sql.setLong(1, space);
            try (var rows = sql.executeQuery()) {
                while (rows.next()) result.add(new Tag(rows.getLong(1), rows.getLong(2), rows.getString(3),rows.getBoolean(4)));
            }
        }
        return List.copyOf(result);
    }

    static String name(String raw) {
        var value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 32
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("名称需要 1 至 32 个字符，不能包含控制字符");
        }
        return value;
    }

    public long createCategory(long space, long parent, String label) throws SQLException {
        return saveCategory(space, 0, parent, label);
    }

    public void renameCategory(long space, long id, String label) throws SQLException {
        if (id <= 0) throw new IllegalArgumentException("请选择分类");
        saveCategory(space, id, 0, label);
    }

    private long saveCategory(long space, long id, long parent, String label) throws SQLException {
        String value = name(label);
        if (value.equals("未分类") || value.equals("全部文件")) throw new IllegalArgumentException("此名称已用于系统视图");
        return repository.transaction((db, unused) -> {
            requireWorkspace(db, space);
            var all = categories(db, space);
            long group = id == 0 ? parent : category(all, id).parentId();
            if (group != 0 && category(all, group).parentId() != 0) {
                throw new IllegalArgumentException("最多支持两级分类");
            }
            if (all.stream().anyMatch(c -> c.parentId() == group && c.id() != id && value.equalsIgnoreCase(c.name()))) {
                throw new IllegalArgumentException("同一层级下已有此分类");
            }
            if (id != 0) return rename(db, false, id, value);
            try (var sql = db.prepareStatement("""
                    INSERT INTO categories(workspace_id,parent_id,name) VALUES (?,NULLIF(?,0),?) RETURNING id
                    """)) {
                sql.setLong(1, space);
                sql.setLong(2, group);
                sql.setString(3, value);
                try (var row = sql.executeQuery()) { row.next(); return row.getLong(1); }
            }
        });
    }

    private static Category category(List<Category> all, long id) {
        return all.stream().filter(c -> c.id() == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("分类不存在或属于其他工作区"));
    }

    public void deleteCategory(long space, long id) throws SQLException {
        repository.transaction((db, unused) -> {
            category(categories(db, space), id);
            try (var reset = db.prepareStatement("""
                    UPDATE workspace_files SET category_id=NULL, origin='PENDING', revision=hex(randomblob(16))
                    WHERE workspace_id=? AND (category_id=? OR category_id IN
                        (SELECT id FROM categories WHERE parent_id=?))
                    """)) {
                reset.setLong(1, space);
                reset.setLong(2, id);
                reset.setLong(3, id);
                reset.executeUpdate();
            }
            delete(db, false, id);
            return null;
        });
    }

    public long createTag(long space, String label) throws SQLException {
        return saveTag(space, 0, label);
    }

    public void renameTag(long space, long id, String label) throws SQLException {
        if (id <= 0) throw new IllegalArgumentException("请选择标签");
        saveTag(space, id, label);
    }

    private long saveTag(long space, long id, String label) throws SQLException {
        String value = name(label);
        return repository.transaction((db, unused) -> {
            if (space != 0) requireWorkspace(db, space);
            var all = tags(db, space);
            if (all.stream().anyMatch(t -> t.workspaceId() == space && t.id() != id && value.equalsIgnoreCase(t.name()))) {
                throw new IllegalArgumentException("同一范围内已有此标签");
            }
            if (id != 0) {
                requireTag(all, space, id);
                return rename(db, true, id, value);
            }
            try (var sql = db.prepareStatement("INSERT INTO tags(workspace_id,name) VALUES(NULLIF(?,0),?) RETURNING id")) {
                sql.setLong(1, space);
                sql.setString(2, value);
                try (var row = sql.executeQuery()) { row.next(); return row.getLong(1); }
            }
        });
    }

    private static void requireTag(List<Tag> all, long space, long id) {
        if (all.stream().noneMatch(t -> t.id() == id && t.workspaceId() == space)) {
            throw new IllegalArgumentException("标签不存在或不在当前范围");
        }
    }

    public void deleteTag(long space, long id) throws SQLException {
        repository.transaction((db, unused) -> {
            requireTag(tags(db, space), space, id);
            delete(db, true, id);
            return null;
        });
    }

    private static long rename(Connection db, boolean tag, long id, String value) throws SQLException {
        try (var sql = db.prepareStatement(tag ? "UPDATE tags SET name=? WHERE id=?"
                : "UPDATE categories SET name=? WHERE id=?")) {
            sql.setString(1, value);
            sql.setLong(2, id);
            sql.executeUpdate();
            return id;
        }
    }

    private static void delete(Connection db, boolean tag, long id) throws SQLException {
        try (var sql = db.prepareStatement(tag ? "DELETE FROM tags WHERE id=?" : "DELETE FROM categories WHERE id=?")) {
            sql.setLong(1, id);
            sql.executeUpdate();
        }
    }

    public View view(long space) throws SQLException {
        return view(space, null);
    }

    View view(long space, FileMetadata target) throws SQLException {
        var versions = repository.versions();
        var files = store.items(space, target);
        return repository.transaction((db, unused) -> {
            requireWorkspace(db, space);
            if (!versions.equals(repository.versions())) throw new CancellationException("文件库已更新，请重试");
            return new View(categories(db, space), tags(db, space), files);
        });
    }

    /** 归类与改标签在同一事务内完成。只改标签时保留原来的分类来源。 */
    public void edit(Item item, long category, Set<Long> selected) throws SQLException {
        update(item, category, Set.copyOf(selected), null);
    }

    record Offer(List<Category> categories, String sourceVersion) {}

    void accept(Item item, long category, Offer offered) throws SQLException {
        update(item, category, item.tags(), offered);
    }

    Offer checkPending(Item item, List<Category> choices) throws SQLException {
        var entry = store.sourceOf(item.file());
        if (!isCurrent(entry.getValue(), item.file())) throw new IllegalArgumentException(STALE);
        return repository.transaction((db, unused) -> {
            if (!repository.isIndexed(db, entry.getKey(), item.file())) throw new IllegalArgumentException(STALE);
            if (!categories(db, item.workspaceId()).equals(choices)) throw new IllegalArgumentException(STALE);
            try (var sql = db.prepareStatement("""
                    SELECT 1 FROM workspace_files WHERE workspace_id=? AND source_id=? AND path=?
                        AND origin='PENDING' AND category_id IS NULL AND revision=?
                    """)) {
                sql.setLong(1, item.workspaceId());
                sql.setLong(2, entry.getKey());
                sql.setString(3, entry.getValue().root().relativize(item.file().path()).toString());
                sql.setString(4, item.revision());
                try (var row = sql.executeQuery()) {
                    if (!row.next()) throw new IllegalArgumentException(STALE);
                }
            }
            return new Offer(choices, repository.activeVersion(db, entry.getKey()));
        });
    }

    private void update(Item item, long categoryId, Set<Long> selected, Offer offered) throws SQLException {
        long space = item.workspaceId();
        var entry = store.sourceOf(item.file());
        if (!isCurrent(entry.getValue(), item.file())) throw new IllegalArgumentException(STALE);
        long source = entry.getKey();
        String path = entry.getValue().root().relativize(item.file().path()).toString();
        repository.transaction((db, unused) -> {
            if (!repository.isIndexed(db, source, item.file())) throw new IllegalArgumentException(STALE);
            var all = categories(db, space);
            if (offered != null && (categoryId <= 0 || !all.equals(offered.categories())
                    || !offered.sourceVersion().equals(repository.activeVersion(db, source)))) {
                throw new IllegalArgumentException(STALE);
            }
            if (categoryId != 0) category(all, categoryId);
            var valid = tags(db, space).stream().map(Tag::id).toList();
            if (!valid.containsAll(selected)) throw new IllegalArgumentException("标签已失效或属于其他工作区");
            // 延迟返回的建议不能覆盖手动修改，也不能指向移出后重新加入的同路径文件。
            String sql = """
                    UPDATE workspace_files SET category_id=NULLIF(?,0),
                        origin=CASE WHEN ? THEN 'AUTO' WHEN IFNULL(category_id,0)<>? THEN 'MANUAL' ELSE origin END,
                        revision=hex(randomblob(16))
                    WHERE workspace_id=? AND source_id=? AND path=? AND revision=?
                    """ + (offered == null ? "" : " AND category_id IS NULL AND origin='PENDING'");
            try (var change = db.prepareStatement(sql)) {
                change.setLong(1, categoryId);
                change.setBoolean(2, offered != null);
                change.setLong(3, categoryId);
                change.setLong(4, space);
                change.setLong(5, source);
                change.setString(6, path);
                change.setString(7, item.revision());
                if (change.executeUpdate() != 1) throw new IllegalArgumentException(STALE);
            }
            if (offered == null) {
                try (var clear = db.prepareStatement(
                        "DELETE FROM file_tags WHERE workspace_id=? AND source_id=? AND path=?")) {
                    clear.setLong(1, space);
                    clear.setLong(2, source);
                    clear.setString(3, path);
                    clear.executeUpdate();
                }
                writeTags(db, space, source, path, selected);
            }
            return null;
        });
    }

    static void writeTags(Connection db, long space, long source, String path, Set<Long> ids) throws SQLException {
        if (ids.isEmpty()) return;
        try (var sql = db.prepareStatement("INSERT INTO file_tags(workspace_id,source_id,path,tag_id) VALUES(?,?,?,?)")) {
            for (long id : ids) {
                sql.setLong(1, space);
                sql.setLong(2, source);
                sql.setString(3, path);
                sql.setLong(4, id);
                sql.addBatch();
            }
            sql.executeBatch();
        }
    }
}
