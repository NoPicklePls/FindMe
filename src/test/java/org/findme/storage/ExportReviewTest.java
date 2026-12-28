package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.FileMetadataReader;
import org.findme.workspace.ExportPlan;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.findme.storage.ExportReview.State.*;
import static org.junit.jupiter.api.Assertions.*;

class ExportReviewTest {
    @TempDir Path temp;
    private ScanRepository repo;
    private ScanSource source;
    private Path file;
    private long id, ws;
    private ExportReview review;

    @BeforeEach void setup() throws Exception {
        repo = new ScanRepository(temp.resolve("lib.db"));
        source = new ScanSource(Files.createDirectory(temp.resolve("课程")), AccessLevel.CONTENT,
                Map.of(), Set.of(), true);
        id = repo.saveProfile(0, "文件", source, false);
        file = Files.writeString(source.root().resolve("报告.txt"), "初稿");
        var store = new WorkspaceStore(repo);
        ws = store.create("课设").id();
        updateIndex();
        store.add(ws, repo.files(id).getFirst());
        var catalog = new WorkspaceCatalog(repo);
        catalog.edit(catalog.view(ws).items().getFirst(), 0,
                Set.of(catalog.createTag(ws, "提交"), catalog.createTag(ws, "复习")));
        export();
        review = new ExportReview(repo);
    }

    private void updateIndex() throws Exception {
        repo.replaceFiles(id, List.of(FileMetadataReader.read(source, file)));
    }

    private void export() throws Exception {
        var view = new WorkspaceCatalog(repo).view(ws);
        var plan = new ExportPlan("课设", ExportPlan.Layout.TAG, view.items(), Map.of(ws, view), List.of(source));
        assertEquals(2, new WorkspaceExporter(repo).export(plan, temp, true).count());
    }

    private ExportReview.Check check() throws Exception {
        var rows = review.check(ws, Set.of(id));
        assertEquals(1, rows.size());
        assertEquals(2, rows.getFirst().baseline().copies());
        return rows.getFirst();
    }

    @Test void reviewIsBoundToObservedAttributesAndLatestExport() throws Exception {
        var first = check();
        assertEquals(SAME, first.state());
        Files.writeString(file, "第二版");
        assertTrue(check().pending());
        review.acknowledge(check());
        review = new ExportReview(new ScanRepository(temp.resolve("lib.db")));
        assertFalse(check().pending());
        Files.writeString(file, "第三版新增文字");
        assertTrue(check().pending());
        updateIndex();
        export();
        assertEquals(SAME, check().state());
        assertNotEquals(first.baseline().destination(), check().baseline().destination());
        new WorkspaceStore(repo).delete(ws);
        assertTrue(review.check(ws, null).isEmpty());
    }

    @Test void distinguishesMissingFromOfflineAndSurvivesPause() throws Exception {
        assertEquals(UNAVAILABLE, review.check(ws, Set.of()).getFirst().state());
        id = repo.saveProfile(id, "文件", source, true);
        assertTrue(review.check(ws, null).isEmpty());
        id = repo.saveProfile(id, "文件", source, false);
        assertEquals(SAME, check().state());
        Files.delete(file);
        repo.replaceFiles(id, List.of());
        assertEquals(MISSING, check().state());
        assertTrue(check().pending());
        repo.revoke(id);
        assertTrue(review.check(ws, null).isEmpty());
    }

    @Test void changingExclusionsForgetsHistory() throws Exception {
        var excluded = new ScanSource(source.root(), AccessLevel.CONTENT, Map.of(), Set.of(file.getFileName()), true);
        id = repo.saveProfile(id, "文件", excluded, false);
        id = repo.saveProfile(id, "文件", source, false);
        assertTrue(review.check(ws, null).isEmpty());
    }
}
