package org.findme.storage;

import org.findme.access.ScanSource;
import org.findme.ai.FilingModel.Decision;
import org.findme.model.FileMetadata;
import org.findme.storage.WorkspaceCatalog.*;
import org.findme.workspace.FileClassifier.Category;

import java.sql.*;
import java.util.*;
import java.util.function.BooleanSupplier;

import static org.findme.storage.WorkspaceStore.*;

/** 分类、标签和撤销凭据共同提交。绝对路径、正文和模型请求不写入整理记录。 */
public final class FilingStore {
    public record Settings(String instructions, boolean automatic, boolean tags) {
        public Settings {
            instructions = instructions.strip();
            if (instructions.length() > 500) throw new IllegalArgumentException("整理要求最多 500 字");
        }
    }
    public record Ticket(Item item, long source, ScanSource scope, String path, String version,
                         List<Category> choices, Settings settings) {}
    public record Entry(long id, String name, String state, String reason, String revision, long target,
                        String tags, String time, boolean current) {}
    private final ScanRepository repo;
    private final WorkspaceStore store;
    public FilingStore(ScanRepository repo) { this.repo = repo; store = new WorkspaceStore(repo); }

    public View view(long space, FileMetadata target) throws SQLException {
        return new WorkspaceCatalog(repo).view(space, target);
    }

    static void initialize(Statement sql) throws SQLException {
        sql.executeUpdate("CREATE TABLE IF NOT EXISTS filing_tags(tag INTEGER PRIMARY KEY REFERENCES tags(id) ON DELETE CASCADE)");
        sql.executeUpdate("""
            CREATE TABLE IF NOT EXISTS filing_preferences(
              space INTEGER PRIMARY KEY REFERENCES workspaces(id) ON DELETE CASCADE,
              instructions TEXT NOT NULL, automatic INTEGER NOT NULL, tags INTEGER NOT NULL)
            """);
        sql.executeUpdate("""
            CREATE TABLE IF NOT EXISTS filing_log(
              id INTEGER PRIMARY KEY AUTOINCREMENT, space INTEGER NOT NULL, source INTEGER NOT NULL,
              path TEXT NOT NULL, revision TEXT NOT NULL, version TEXT NOT NULL,
              state TEXT NOT NULL, reason TEXT NOT NULL, target INTEGER NOT NULL, title TEXT NOT NULL,
              previous INTEGER NOT NULL, origin TEXT NOT NULL, labels TEXT NOT NULL, added TEXT NOT NULL,
              created TEXT DEFAULT (datetime('now','localtime')),
              FOREIGN KEY(space,source,path) REFERENCES workspace_files(workspace_id,source_id,path) ON DELETE CASCADE)
            """);
        sql.executeUpdate("CREATE INDEX IF NOT EXISTS filing_space ON filing_log(space,state,revision)");
    }

    private static PreparedStatement query(Connection db, String sql, Object... values) throws SQLException {
        var p = db.prepareStatement(sql);
        for (int i = 0; i < values.length; i++) p.setObject(i + 1, values[i]);
        return p;
    }

    private static int change(Connection db, String sql, Object... args) throws SQLException {
        try (var p = query(db, sql, args)) { return p.executeUpdate(); }
    }

    private static Settings read(Connection db, long space) throws SQLException {
        requireWorkspace(db, space);
        try (var p = query(db, "SELECT instructions,automatic,tags FROM filing_preferences WHERE space=?", space);
             var r = p.executeQuery()) {
            return r.next() ? new Settings(r.getString(1), r.getBoolean(2), r.getBoolean(3)) : new Settings("", true, true);
        }
    }
    public Settings settings(long space) throws SQLException { return repo.transaction((db,x) -> read(db, space)); }
    static void save(Connection db, long space, Settings settings) throws SQLException {
        change(db, "INSERT OR REPLACE INTO filing_preferences VALUES(?,?,?,?)",
                space, settings.instructions(), settings.automatic(), settings.tags());
    }
    public void configure(long space, Settings settings) throws SQLException {
        repo.transaction((db,x) -> {
            if (!read(db, space).equals(settings)) {
                save(db, space, settings);
                change(db, "UPDATE filing_log SET state='已失效' WHERE space=? AND state='待确认'", space);
            }
            return null;
        });
    }

    /** 只由确认按钮调用。重复路径合并，出错整批回滚，不删除或更名已有分类。 */
    public void applyOutline(long space, String text) throws SQLException {
        var lines = text.lines().map(String::strip).filter(s -> !s.isBlank()).toList();
        if (lines.isEmpty() || lines.size() > 48) throw new IllegalArgumentException("请填写 1 至 48 行分类");
        repo.transaction((db,x) -> {
            requireWorkspace(db, space);
            var all = new ArrayList<>(WorkspaceCatalog.categories(db, space));
            for (String line : lines) {
                String[] parts = line.split("/", -1);
                if (parts.length > 2) throw new IllegalArgumentException("最多两级，请按 一级分类/子分类 填写");
                long parent = 0;
                for (String part : parts) {
                    String label = WorkspaceCatalog.name(part);
                    if (Set.of("未分类","全部文件","待确认").contains(label))
                        throw new IllegalArgumentException("不能使用系统分类名称");
                    long group = parent;
                    var existing = all.stream().filter(c -> c.parentId() == group && c.name().equalsIgnoreCase(label)).findFirst();
                    if (existing.isPresent()) parent = existing.get().id();
                    else try (var p = query(db, "INSERT INTO categories(workspace_id,parent_id,name) VALUES(?,NULLIF(?,0),?) RETURNING id", space, group, label);
                              var r = p.executeQuery()) {
                        r.next();
                        parent = r.getLong(1);
                        all.add(new Category(parent, group, label));
                    }
                }
            }
            return null;
        });
    }

    public Ticket prepare(Item item, List<Category> choices, Settings settings) throws SQLException {
        var entry = store.sourceOf(item.file());
        var ticket = new Ticket(item, entry.getKey(), entry.getValue(),
                entry.getValue().root().relativize(item.file().path()).toString(),
                repo.versions().get(entry.getKey()), choices, settings);
        check(ticket);
        return ticket;
    }

    public void check(Ticket t) throws SQLException {
        repo.transaction((db,x) -> { verify(db,t); return null; });
    }

    private void verify(Connection db, Ticket t) throws SQLException {
        var i = t.item();
        if (t.version() == null || !t.version().equals(repo.activeVersion(db, t.source()))
                || !repo.isIndexed(db,t.source(),i.file()) || !isCurrent(t.scope(),i.file())
                || !t.settings().equals(read(db,i.workspaceId()))
                || !t.choices().equals(WorkspaceCatalog.categories(db,i.workspaceId()))) throw new IllegalArgumentException(STALE);
        try (var p = query(db,"SELECT 1 FROM workspace_files WHERE workspace_id=? AND source_id=? AND path=? AND revision=?",
                i.workspaceId(),t.source(),t.path(),i.revision()); var r = p.executeQuery()) {
            if (!r.next()) throw new IllegalArgumentException(STALE);
        }
    }

    private static String title(List<Category> choices, long id) {
        if (id == 0) return "";
        var c = choices.stream().filter(v -> v.id() == id).findFirst().orElseThrow(() -> new IllegalArgumentException(STALE));
        return c.parentId() == 0 ? c.name() : title(choices,c.parentId()) + " / " + c.name();
    }

    public void record(Ticket t, Decision d, BooleanSupplier active) throws SQLException {
        repo.transaction((db,x) -> {
            verify(db,t);
            if (t.item().origin() == Origin.MANUAL || !active.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            String state = switch (d.level()) {
                case "high" -> "已归类";
                case "review" -> "待确认";
                case "none" -> "未匹配";
                case "error" -> "失败";
                default -> throw new IllegalArgumentException(STALE);
            };
            write(db,t,d,state,Origin.AUTO);
            if (!active.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            return null;
        });
    }

    private void write(Connection db, Ticket t, Decision d, String state, Origin origin) throws SQLException {
        var i = t.item();
        long space = i.workspaceId();
        String label = title(t.choices(),d.categoryId());
        String revision = i.revision();
        var added = new ArrayList<String>();
        change(db,"UPDATE filing_log SET state='已替代' WHERE space=? AND revision=? AND state='待确认'",space,revision);
        if (state.equals("已归类") || state.equals("已确认") || state.equals("已忽略")) {
            revision = replace(db,t,d.categoryId(),origin);
            if (t.settings().tags()) for (String word : d.tags()) {
                String tag = "AI · " + WorkspaceCatalog.name(word);
                int created = change(db,"INSERT OR IGNORE INTO tags(workspace_id,name) VALUES(?,?)",space,tag);
                try (var p = query(db,"SELECT id, id IN (SELECT tag FROM filing_tags) FROM tags WHERE workspace_id=? AND name=?",space,tag);
                     var r = p.executeQuery()) {
                    if (!r.next()) throw new IllegalArgumentException(STALE);
                    long id = r.getLong(1);
                    if (created == 1) change(db,"INSERT INTO filing_tags(tag) VALUES(?)",id);
                    else if (!r.getBoolean(2)) continue; // 与手动标签重名时不得借用用户的任务标签。
                    if (change(db,"INSERT OR IGNORE INTO file_tags(workspace_id,source_id,path,tag_id) VALUES(?,?,?,?)",
                            space,t.source(),t.path(),id) > 0) added.add(Long.toString(id));
                }
            }
        }
        change(db,"""
            INSERT INTO filing_log(space,source,path,revision,version,state,reason,target,title,previous,origin,labels,added)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,space,t.source(),t.path(),revision,t.version(),state,d.reason(),d.categoryId(),label,
                i.categoryId(),i.origin().name(),String.join(",",d.tags()),String.join(",",added));
    }

    private static String replace(Connection db, Ticket t, long category, Origin origin) throws SQLException {
        String next = UUID.randomUUID().toString();
        if (change(db,"""
            UPDATE workspace_files SET category_id=NULLIF(?,0),origin=?,revision=?
            WHERE workspace_id=? AND source_id=? AND path=? AND revision=?
            """,category,origin.name(),next,t.item().workspaceId(),t.source(),t.path(),t.item().revision()) != 1)
            throw new IllegalArgumentException(STALE);
        return next;
    }

    public List<Entry> history(long space, View view) throws SQLException {
        var files = new HashMap<String,Item>();
        for (var item : view.items()) files.put(item.revision(),item);
        var versions = repo.versions();
        return repo.transaction((db,x) -> {
            var result = new ArrayList<Entry>();
            try (var p = query(db,"""
                    SELECT l.*,w.revision current_rev FROM filing_log l JOIN workspace_files w
                    ON w.workspace_id=l.space AND w.source_id=l.source AND w.path=l.path
                    WHERE l.space=? ORDER BY l.id DESC
                    """,space); var r = p.executeQuery()) {
                while (r.next()) {
                    var file = files.get(r.getString("current_rev"));
                    if (file == null) continue;
                    String rev = r.getString("revision"), state = r.getString("state");
                    long target = r.getLong("target");
                    boolean current = file.revision().equals(rev);
                    if (state.equals("待确认") && (!current || !Objects.equals(versions.get(r.getLong("source")),r.getString("version"))
                            || view.categories().stream().noneMatch(c -> c.id() == target)
                            || !title(view.categories(),target).equals(r.getString("title")))) {
                        state = "已失效";
                        current = false;
                    }
                    String reason = r.getString("reason");
                    if (target != 0) reason = r.getString("title") + " · " + reason;
                    result.add(new Entry(r.getLong("id"),file.file().fileName(),state,reason,rev,target,
                            r.getString("labels"),r.getString("created"),current));
                }
            }
            return List.copyOf(result);
        });
    }

    /** 用户确认或忽略后锁定手动选择。撤销仅删除本次新增的标签关联。 */
    public void resolve(Item item, long id, String action) throws SQLException {
        var t = prepare(item,new WorkspaceCatalog(repo).view(item.workspaceId()).categories(),settings(item.workspaceId()));
        repo.transaction((db,x) -> {
            verify(db,t);
            try (var p = query(db,"SELECT * FROM filing_log WHERE id=? AND space=? AND revision=?",id,item.workspaceId(),item.revision());
                 var r = p.executeQuery()) {
                if (!r.next()) throw new IllegalArgumentException(STALE);
                String state = r.getString("state");
                if (action.equals("撤销") && Set.of("已归类","已确认","已忽略").contains(state)) {
                    long old = r.getLong("previous");
                    title(t.choices(),old);
                    replace(db,t,old,Origin.valueOf(r.getString("origin")));
                    for (String tag : r.getString("added").split(",")) if (!tag.isEmpty())
                        change(db,"DELETE FROM file_tags WHERE workspace_id=? AND source_id=? AND path=? AND tag_id=?",
                                item.workspaceId(),t.source(),t.path(),Long.parseLong(tag));
                    change(db,"UPDATE filing_log SET state='已撤销' WHERE id=?",id);
                } else if (state.equals("待确认") && Set.of("采纳","忽略").contains(action)) {
                    long target = r.getLong("target");
                    if (!t.version().equals(r.getString("version")) || !title(t.choices(),target).equals(r.getString("title")))
                        throw new IllegalArgumentException(STALE);
                    boolean yes = action.equals("采纳");
                    String labels = r.getString("labels");
                    write(db,t,new Decision(yes ? target : item.categoryId(),"high",yes ? r.getString("reason") : "保留原分类",
                            yes && !labels.isEmpty() ? List.of(labels.split(",")) : List.of()),yes ? "已确认" : "已忽略",Origin.MANUAL);
                } else throw new IllegalArgumentException(STALE);
            }
            return null;
        });
    }
}
