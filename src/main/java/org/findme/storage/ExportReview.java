package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;

/** 每个工作区按来源和原路径核对最近一次成功导出。只读取原件属性。 */
public final class ExportReview {
    public enum State { CHANGED, MISSING, UNAVAILABLE, SAME }

    public record Baseline(long id, long source, String relative, Instant time, String destination,
                           boolean zip, String entry, int copies, String properties, String reviewed) {}

    public record Check(Baseline baseline, Path original, State state, String observed) {
        public boolean pending() {
            return state != State.SAME && state != State.UNAVAILABLE && !observed.equals(baseline.reviewed());
        }
    }

    private final ScanRepository repository;

    public ExportReview(ScanRepository repository) { this.repository = repository; }

    static void initialize(Statement sql) throws SQLException {
        boolean migrated;
        try (var row = sql.executeQuery("SELECT 1 FROM pragma_table_info('export_files') WHERE name='reviewed'")) {
            migrated = row.next();
        }
        if (!migrated) sql.executeUpdate("ALTER TABLE export_files ADD COLUMN reviewed TEXT");
        sql.executeUpdate("CREATE INDEX IF NOT EXISTS export_lookup ON export_files(workspace_id, source_id, path, id)");
        sql.executeUpdate("""
                CREATE TRIGGER IF NOT EXISTS clear_workspace_exports AFTER DELETE ON workspaces
                BEGIN DELETE FROM export_files WHERE workspace_id=OLD.id; END
                """);
    }

    // 同一来源变更规则时，旧编号的级联删除和新编号的恢复在一个事务内完成。
    static void stage(Connection db, long id) throws SQLException {
        try (var copy = db.prepareStatement("CREATE TEMP TABLE saved_exports AS SELECT * FROM export_files WHERE source_id=?")) {
            copy.setLong(1, id);
            copy.executeUpdate();
        }
        try (var sql = db.createStatement()) {
            sql.executeUpdate("CREATE INDEX saved_paths ON saved_exports(path)");
        }
    }

    static void restore(Connection db, long id, ScanSource source) throws SQLException {
        try (var query = db.createStatement();
             var rows = query.executeQuery("SELECT DISTINCT path FROM saved_exports");
             var restore = db.prepareStatement("""
                     INSERT INTO export_files(id, exported_at, destination, zipped, entry, workspace_id,
                         source_id, path, size_bytes, created_at, modified_at, reviewed)
                     SELECT id, exported_at, destination, zipped, entry, workspace_id,
                         ?, path, size_bytes, created_at, modified_at, reviewed FROM saved_exports WHERE path=?
                     """)) {
            while (rows.next()) {
                String path = rows.getString(1);
                if (AccessPolicy.forFile(source, source.root().resolve(path)) == AccessLevel.NONE) continue;
                restore.setLong(1, id);
                restore.setString(2, path);
                restore.addBatch();
            }
            restore.executeBatch();
        }
    }

    private List<Baseline> latest(long workspace) throws SQLException {
        return repository.transaction((db, unused) -> {
            var history = new ArrayList<Baseline>();
            try (var query = db.prepareStatement("""
                    WITH recent AS (
                        SELECT *, row_number() OVER (PARTITION BY source_id,path ORDER BY id DESC) AS position,
                            count(*) OVER (PARTITION BY source_id,path,exported_at,destination) AS copies
                        FROM export_files WHERE workspace_id=?
                    )
                    SELECT * FROM recent WHERE position=1 ORDER BY id DESC
                    """)) {
                query.setLong(1, workspace);
                try (var row = query.executeQuery()) {
                    while (row.next()) {
                        history.add(new Baseline(row.getLong("id"), row.getLong("source_id"), row.getString("path"),
                                Instant.parse(row.getString("exported_at")), row.getString("destination"),
                                row.getBoolean("zipped"), row.getString("entry"), row.getInt("copies"),
                                row.getLong("size_bytes") + "|" + row.getString("created_at") + "|" + row.getString("modified_at"),
                                row.getString("reviewed")));
                    }
                }
            }
            return history;
        });
    }

    public List<Check> check(long workspace, Set<Long> online) throws SQLException {
        var versions = repository.versions();
        var sources = repository.sources();
        var checks = new ArrayList<Check>();
        for (var base : latest(workspace)) {
            var source = sources.get(base.source());
            if (source == null || source.level() == AccessLevel.NONE) continue;
            Path path = source.root().resolve(base.relative()).normalize();
            if (AccessPolicy.forFile(source, path) == AccessLevel.NONE) continue;
            if (online != null && !online.contains(base.source())) {
                checks.add(new Check(base, path, State.UNAVAILABLE, ""));
                continue;
            }
            checks.add(compare(base, source, path));
        }
        if (!versions.equals(repository.versions())) throw new CancellationException("来源已更新，请重新核对");
        checks.sort(Comparator.comparing((Check c) -> !c.pending()).thenComparing(Check::state));
        return List.copyOf(checks);
    }

    private static Check compare(Baseline base, ScanSource source, Path path) {
        try {
            FileMetadata file = FileMetadataReader.read(source, path);
            String properties = file.sizeBytes() + "|" + file.creationTime() + "|" + file.lastModifiedTime();
            return new Check(base, path, properties.equals(base.properties()) ? State.SAME : State.CHANGED, properties);
        } catch (NoSuchFileException ex) {
            if (Files.isDirectory(source.root(), LinkOption.NOFOLLOW_LINKS)) {
                return new Check(base, path, State.MISSING, "missing");
            }
        } catch (IOException | SecurityException ignored) {
            // 权限、链接或临时 I/O 故障不能作为文件已消失的依据。
        }
        return new Check(base, path, State.UNAVAILABLE, "");
    }

    /** 记录用户看到的属性。若复核期间又发生变化，下次检查仍会提醒。 */
    public void acknowledge(Check check) throws SQLException {
        if (!check.pending()) return;
        repository.transaction((db, unused) -> {
            try (var update = db.prepareStatement("UPDATE export_files SET reviewed=? WHERE id=? AND source_id=?")) {
                update.setString(1, check.observed());
                update.setLong(2, check.baseline().id());
                update.setLong(3, check.baseline().source());
                if (update.executeUpdate() == 0) throw new IllegalArgumentException("来源已变化，请重新核对");
            }
            return null;
        });
    }
}
