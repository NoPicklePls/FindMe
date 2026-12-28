package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.FileMetadataReader;
import org.findme.workspace.ExportPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceExporterTest {
    @Test void folderZipAndPartialExport(@TempDir Path temp) throws Exception {
        var root = Files.createDirectory(temp.resolve("资料"));
        var out = Files.createDirectory(temp.resolve("输出"));
        var db = temp.resolve("library.db");
        var repo = new ScanRepository(db);
        var source = new ScanSource(root, AccessLevel.CONTENT,
                Map.of(Path.of("只看名称"), AccessLevel.METADATA), Set.of(), true);
        var id = repo.saveProfile(0, "资料", source, false);
        var files = new java.util.ArrayList<org.findme.model.FileMetadata>();
        for (String dir : List.of("初稿", "终稿", "只看名称")) {
            var path = Files.createDirectory(root.resolve(dir)).resolve("报告.txt");
            files.add(FileMetadataReader.read(source, Files.writeString(path, dir)));
        }
        repo.replaceFiles(id, files);
        var store = new WorkspaceStore(repo);
        var ws = store.create("作业").id();
        var catalog = new WorkspaceCatalog(repo);
        var parent = catalog.createCategory(ws, 0, "课程");
        var child = catalog.createCategory(ws, parent, "报告");
        var tag = catalog.createTag(ws, "待交");
        var other = catalog.createTag(0, "../复习");
        for (var file : files) store.add(ws, file);
        for (var item : catalog.view(ws).items()) catalog.edit(item, child, Set.of(tag, other));
        var view = catalog.view(ws);
        var exporter = new WorkspaceExporter(repo);
        Files.createDirectory(out.resolve("作业"));
        var plan = new ExportPlan("作业", ExportPlan.Layout.CATEGORY, view.items(), Map.of(ws, view), List.of(source));
        var folder = exporter.export(plan, out, false);
        assertEquals(2, folder.count());
        assertEquals(1, folder.issues().size());
        assertEquals("作业 (1)", folder.output().getFileName().toString());
        var dir = folder.output().resolve("课程/报告");
        assertEquals(Set.of("初稿", "终稿"), Set.of(Files.readString(dir.resolve("报告.txt")),
                Files.readString(dir.resolve("报告 (1).txt"))));

        var tags = new ExportPlan("作业", ExportPlan.Layout.TAG, view.items(), Map.of(ws, view), List.of(source));
        var archive = exporter.export(tags, out, true);
        try (var zip = new ZipFile(archive.output().toFile())) {
            assertEquals(4, zip.size());
            assertNotNull(zip.getEntry("待交/报告 (1).txt"));
            assertTrue(zip.stream().noneMatch(e -> e.getName().contains("../")));
        }

        var flat = new ExportPlan("作业", ExportPlan.Layout.FLAT, view.items(), Map.of(ws, view), List.of(source));
        Files.delete(files.getFirst().path());
        var partial = exporter.export(flat, out, false);
        assertEquals(1, partial.count());
        assertEquals(2, partial.issues().size());
        assertEquals("终稿", Files.readString(files.get(1).path()));
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + db);
             var sql = connection.createStatement(); var rows = sql.executeQuery("SELECT count(*) FROM export_files")) {
            assertEquals(7, rows.getInt(1));
        }
        try (var outputs = Files.list(out)) {
            assertEquals(4, outputs.count());
        }
    }
}
