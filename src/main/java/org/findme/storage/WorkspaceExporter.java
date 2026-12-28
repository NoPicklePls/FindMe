package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.workspace.ExportPlan;
import org.findme.workspace.ExportPlan.Copy;

import java.io.IOException;
import java.nio.file.*;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 在用户选定的目录内暂存副本，确认可用后再发布为新文件夹或 ZIP。 */
public final class WorkspaceExporter {
    public record Result(Path output, int count, List<String> issues) {}
    private record Saved(Copy copy, long source, String path) {}
    private final ScanRepository repository;

    public WorkspaceExporter(ScanRepository repository) { this.repository = repository; }

    static void initialize(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS export_files (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    exported_at TEXT NOT NULL, destination TEXT NOT NULL, zipped INTEGER NOT NULL,
                    entry TEXT NOT NULL, workspace_id INTEGER NOT NULL,
                    source_id INTEGER NOT NULL REFERENCES sources(id) ON DELETE CASCADE,
                    path TEXT NOT NULL, size_bytes INTEGER NOT NULL, created_at TEXT NOT NULL, modified_at TEXT NOT NULL
                )
                """);
    }

    public Result export(ExportPlan plan, Path directory, boolean zip) throws IOException {
        var issues = new ArrayList<>(plan.skipped());
        var saved = new ArrayList<Saved>();
        var parent = directory.toRealPath();
        Path stage = Files.createTempDirectory(parent, ".findme-");
        Path archive = null;
        Path output = null;
        try {
            for (var copy : plan.copies()) {
                Path target = stage.resolve(copy.relative()).normalize();
                if (!target.startsWith(stage)) throw new IOException("导出路径无效");
                try {
                    saved.add(writeCopy(copy, target));
                } catch (IOException | SQLException | IllegalArgumentException | CancellationException ex) {
                    issues.add(copy.item().file().path() + " → " + copy.relative() + "　" + ex.getMessage());
                }
            }
            if (!saved.isEmpty()) {
                if (zip) {
                    archive = Files.createTempFile(parent, ".findme-", ".tmp");
                    try (var stream = new ZipOutputStream(Files.newOutputStream(archive))) {
                        for (var entry : saved) {
                            Path path = entry.copy().relative();
                            stream.putNextEntry(new ZipEntry(path.toString().replace('\\', '/')));
                            Files.copy(stage.resolve(path), stream);
                            stream.closeEntry();
                        }
                    }
                }
                output = publish(zip ? archive : stage, parent, plan.name(), zip);
                if (zip) archive = null;
                else stage = null;
                try {
                    recordExport(output, zip, saved);
                } catch (SQLException ex) {
                    issues.add("副本已导出，但历史记录未保存");
                }
            }
        } finally {
            if (archive != null) cleanup(archive, issues);
            if (stage != null) {
                for (var entry : saved) cleanup(stage.resolve(entry.copy().relative()), issues);
                var directories = new LinkedHashSet<Path>();
                for (var copy : plan.copies()) {
                    for (Path p = copy.relative().getParent(); p != null; p = p.getParent()) directories.add(p);
                }
                for (var p : directories.stream().sorted(Comparator.reverseOrder()).toList()) {
                    cleanup(stage.resolve(p), issues);
                }
                cleanup(stage, issues);
            }
        }
        return new Result(output, saved.size(), List.copyOf(issues));
    }

    private static void cleanup(Path path, List<String> issues) {
        try { Files.deleteIfExists(path); }
        catch (IOException e) { issues.add("临时项清理失败　" + path); }
    }

    private Saved writeCopy(Copy copy, Path target) throws IOException, SQLException {
        var item = copy.item();
        var file = item.file();
        var source = new WorkspaceStore(repository).sourceOf(file);
        if (AccessPolicy.forFile(source.getValue(), file.path()) != AccessLevel.CONTENT) {
            throw new IOException("需要正文读取权限");
        }
        check(item, source.getKey());
        Files.createDirectories(target.getParent());
        boolean complete = false;
        Files.createFile(target);
        try {
            try (var in = Files.newInputStream(file.path(), LinkOption.NOFOLLOW_LINKS);
                 var out = Files.newOutputStream(target, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                if (in.transferTo(out) != file.sizeBytes()) throw new IOException("文件大小已变化");
            }
            check(item, source.getKey());
            complete = true;
            return new Saved(copy, source.getKey(), source.getValue().root().relativize(file.path()).toString());
        } finally {
            if (!complete) Files.deleteIfExists(target);
        }
    }

    private void check(Item item, long sourceId) throws SQLException, IOException {
        var view = new WorkspaceCatalog(repository).view(item.workspaceId(), item.file());
        var source = repository.sources().get(sourceId);
        if (!view.items().contains(item) || source == null
                || AccessPolicy.forFile(source, item.file().path()) != AccessLevel.CONTENT) {
            throw new IOException("文件、归类或授权已变化，请刷新后重试");
        }
    }

    private static Path publish(Path from, Path parent, String name, boolean zip) throws IOException {
        for (int n = 0; ; n++) {
            String suffix = n == 0 ? "" : " (" + n + ")";
            Path to = parent.resolve(name + suffix + (zip ? ".zip" : ""));
            try {
                return Files.move(from, to);
            } catch (FileAlreadyExistsException conflict) {
                // 不覆盖已有输出，即使用户连续导出同一个工作区。
            }
        }
    }

    private void recordExport(Path output, boolean zip, List<Saved> entries) throws SQLException {
        String time = Instant.now().toString();
        repository.transaction((db, unused) -> {
            try (var sql = db.prepareStatement("""
                    INSERT INTO export_files(exported_at,destination,zipped,entry,workspace_id,source_id,
                        path,size_bytes,created_at,modified_at) VALUES (?,?,?,?,?,?,?,?,?,?)
                    """)) {
                for (var entry : entries) {
                    var item = entry.copy().item();
                    var file = item.file();
                    sql.setString(1, time);
                    sql.setString(2, output.toString());
                    sql.setBoolean(3, zip);
                    sql.setString(4, entry.copy().relative().toString());
                    sql.setLong(5, item.workspaceId());
                    sql.setLong(6, entry.source());
                    sql.setString(7, entry.path());
                    sql.setLong(8, file.sizeBytes());
                    sql.setString(9, file.creationTime().toString());
                    sql.setString(10, file.lastModifiedTime().toString());
                    sql.addBatch();
                }
                sql.executeBatch();
            }
            return null;
        });
    }
}
