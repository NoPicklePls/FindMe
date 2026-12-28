package org.findme.storage;

import org.findme.access.ScanSource;
import org.findme.ai.CloudAssistant;
import org.findme.ai.CloudModel;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.WorkspaceCatalog.Origin;
import org.findme.workspace.FileClassifier;
import org.findme.workspace.FileClassifier.Suggestion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.findme.storage.ClassificationService.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceCatalogTest {
    @TempDir Path temp;
    private ScanRepository repo;
    private WorkspaceStore store;
    private WorkspaceCatalog catalog;
    private long a, b, sourceId, parent, child;
    private ScanSource source;
    private FileMetadata file;

    @BeforeEach void setup() throws Exception {
        repo = new ScanRepository(temp.resolve("library.db"));
        source = new ScanSource(Files.createDirectory(temp.resolve("外部资料")));
        file = FileMetadataReader.read(source, Files.writeString(source.root().resolve("设计.docx"), "原件"));
        sourceId = repo.saveProfile(0, "资料", source, false);
        repo.replaceFiles(sourceId, List.of(file));
        store = new WorkspaceStore(repo);
        catalog = new WorkspaceCatalog(repo);
        a = store.create("课程").id();
        b = store.create("复习").id();
        parent = catalog.createCategory(a, 0, "文档");
        child = catalog.createCategory(a, parent, "报告");
        store.add(a, file);
    }

    private WorkspaceCatalog.Item item() throws Exception {
        return catalog.view(a).items().getFirst();
    }

    @Test void limitsDepthAndChecksScopeAndNames() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> catalog.createCategory(a, child, "三级"));
        assertThrows(IllegalArgumentException.class, () -> catalog.createCategory(b, parent, "跨区"));
        assertThrows(IllegalArgumentException.class, () -> catalog.createCategory(a, parent, " 报告 "));
        assertThrows(IllegalArgumentException.class, () -> catalog.createCategory(a, 0, "未分类"));
        long id = catalog.createCategory(a, 0, "报告");
        catalog.renameCategory(a, id, "复习");
        assertThrows(IllegalArgumentException.class, () -> catalog.renameCategory(a, id, "文档"));
        assertThrows(IllegalArgumentException.class, () -> catalog.deleteCategory(b, parent));
        assertEquals(3, catalog.view(a).categories().size());
    }

    @Test void keepsIndependentCategoriesAndTagScopesAndDeletesSafely() throws Exception {
        store.add(b, file);
        var global = catalog.createTag(0, "待交");
        var local = catalog.createTag(a, "待交");
        var foreign = catalog.createTag(b, "复习");
        long other = catalog.createCategory(b, 0, "试题");
        assertThrows(IllegalArgumentException.class, () -> catalog.edit(item(), other, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> catalog.edit(item(), child, Set.of(foreign)));
        assertEquals(0, item().categoryId());
        catalog.edit(item(), child, Set.of(local, global));
        catalog.edit(catalog.view(b).items().getFirst(), other, Set.of(global));
        assertEquals(2, catalog.view(b).tags().size());
        assertThrows(IllegalArgumentException.class, () -> catalog.deleteTag(b, global));
        catalog.renameTag(0, global, "本周待交");
        assertEquals("本周待交", catalog.view(b).tags().getFirst().name());
        catalog.deleteCategory(a, parent);
        assertTrue(catalog.view(a).categories().isEmpty());
        assertEquals(0, item().categoryId());
        assertEquals(Set.of(local, global), item().tags());
        catalog.deleteTag(0, global);
        assertEquals(Set.of(local), item().tags());
        assertTrue(catalog.view(b).items().getFirst().tags().isEmpty());
        store.delete(b);
        assertEquals(List.of(file), store.files(a));
        assertEquals("原件", Files.readString(file.path()));
    }

    @Test void retainsFilingWhenPausedOrReopenedButNotAfterRevocation() throws Exception {
        var tag = catalog.createTag(a, "重点");
        catalog.edit(item(), child, Set.of(tag));
        var paused = repo.saveProfile(sourceId, "资料", source, true);
        assertTrue(catalog.view(a).items().isEmpty());
        long resumed = repo.saveProfile(paused, "资料", source, false);
        repo.replaceFiles(resumed, List.of(file));
        var reopened = new WorkspaceCatalog(new ScanRepository(temp.resolve("library.db")));
        assertEquals(child, reopened.view(a).items().getFirst().categoryId());
        assertEquals(Set.of(tag), item().tags());
        repo.revoke(resumed);
        repo.replaceFiles(repo.saveSource(source), List.of(file));
        store.add(a, file);
        assertEquals(Origin.PENDING, item().origin());
        assertTrue(item().tags().isEmpty());
    }

    @Test void upgradesOldMembershipsInPlace() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + temp.resolve("library.db"));
             var sql = connection.createStatement()) {
            sql.executeUpdate("DROP TABLE file_tags");
            sql.executeUpdate("ALTER TABLE workspace_files DROP COLUMN category_id");
            sql.executeUpdate("ALTER TABLE workspace_files DROP COLUMN revision");
            sql.executeUpdate("ALTER TABLE workspace_files DROP COLUMN origin");
            sql.executeUpdate("DROP TABLE categories");
            sql.executeUpdate("DROP TABLE tags");
        }
        var reopened = new WorkspaceCatalog(new ScanRepository(temp.resolve("library.db")));
        var old = reopened.view(a).items().getFirst();
        assertEquals(file, old.file());
        assertNotNull(old.revision());
        assertEquals(Origin.PENDING, old.origin());
        long target = reopened.createCategory(a, 0, "资料");
        reopened.edit(old, target, Set.of());
        assertEquals(target, item().categoryId());
    }

    @Test void injectedClassifierRunsOnceAfterAddingAndReceivesOnlyMetadataAndOptions() throws Exception {
        store.remove(a, file);
        AtomicInteger calls = new AtomicInteger();
        var automatic = new WorkspaceStore(repo, input -> {
            calls.incrementAndGet();
            assertEquals("设计.docx", input.fileName());
            assertEquals("docx", input.extension());
            assertEquals(file.sizeBytes(), input.sizeBytes());
            assertEquals(file.lastModifiedTime(), input.lastModifiedTime());
            assertEquals(catalog.view(a).categories(), input.categories());
            assertThrows(UnsupportedOperationException.class, () -> input.categories().clear());
            return Optional.of(new Suggestion(child, "文档"));
        });
        assertTrue(automatic.add(a, file));
        assertFalse(automatic.add(a, file));
        assertEquals(1, calls.get());
        assertEquals(child, item().categoryId());
        assertEquals(Origin.AUTO, item().origin());
        catalog.edit(item(), parent, Set.of());
        assertEquals(Origin.MANUAL, item().origin());
    }

    @Test void cloudAdapterRespectsSeparateConsentAndManualOverrides() throws Exception {
        var assistant = new CloudAssistant();
        var calls = new AtomicInteger();
        CloudModel model = (task, json) -> {
            assertEquals(CloudModel.Task.CLASSIFY, task);
            assertFalse(json.contains("外部资料"));
            assertFalse(json.contains("原件"));
            calls.incrementAndGet();
            return "{\"categoryId\":" + child + "}";
        };
        assistant.enable(model, false);
        assertEquals(NO_MATCH, classify(assistant).status());
        assertEquals(0, calls.get());
        assistant.enable(model, true);
        store.remove(a, file);
        assertTrue(new WorkspaceStore(repo, assistant).add(a, file));
        assertEquals(child, item().categoryId());
        assertEquals(Origin.AUTO, item().origin());
        catalog.edit(item(), parent, Set.of());
        assertEquals(SKIPPED, classify(assistant).status());
        assertEquals(1, calls.get());
        assertEquals(parent, item().categoryId());
    }

    private ClassificationService.Result classify(FileClassifier classifier) {
        return new ClassificationService(repo, classifier).classify(a, file);
    }

    @Test void rejectsUnavailableInvalidOrForeignAnswersWithoutLosingTheMember() throws Exception {
        var foreign = catalog.createCategory(b, 0, "外部");
        assertEquals(INVALID, classify(in -> Optional.of(new Suggestion(foreign, ""))).status());
        assertEquals(NO_MATCH, classify(in -> Optional.empty()).status());
        assertEquals(FAILED, classify(in -> {throw new java.io.IOException();}).status());
        assertEquals(Origin.PENDING, item().origin());
        assertEquals(List.of(file), store.files(a));
    }

    @Test void aManualCorrectionAlwaysWinsEvenIfLaterCleared() throws Exception {
        var result = classify(in -> {
            catalog.edit(item(), parent, Set.of());
            return Optional.of(new Suggestion(child, ""));
        });
        assertEquals(STALE, result.status());
        assertEquals(parent, item().categoryId());
        catalog.edit(item(), 0, Set.of());
        assertEquals(SKIPPED, classify(in -> fail("不应调用")).status());
    }

    @Test void ignoresLateDecisionsAfterRejoiningOrRenamingOrLosingAuthorization() throws Exception {
        var answer = Optional.of(new Suggestion(child, "报告"));
        assertEquals(STALE, classify(in -> {store.remove(a, file);store.add(a, file);return answer;}).status());
        assertEquals(STALE, classify(in -> {catalog.renameCategory(a, child, "新名称");return answer;}).status());
        assertEquals(STALE, classify(in -> {repo.revoke(sourceId);return answer;}).status());
        assertTrue(catalog.view(a).items().isEmpty());
    }

    @Test void skipsStaleAnswerWhenIndexWasRebuiltWithIdenticalMetadata() throws Exception {
        var result = classify(in -> {
            repo.replaceFiles(sourceId, List.of(file));
            return Optional.of(new Suggestion(child, "旧索引"));
        });
        assertEquals(STALE, result.status());
        assertEquals(Origin.PENDING, item().origin());
    }

    @Test void rejectsChangedFilesAndHandlesOutstandingItemsIndependently() throws Exception {
        var second = FileMetadataReader.read(source, Files.createFile(source.root().resolve("新文件")));
        repo.replaceFiles(sourceId, List.of(file, second));
        store.add(a, second);
        var worker = new ClassificationService(repo, in -> {
            if (in.fileName().equals(file.fileName())) Files.writeString(file.path(), "更新后的内容");
            return Optional.of(new Suggestion(child, ""));
        });
        var results = worker.classifyPending(a);
        assertEquals(Set.of(APPLIED, STALE), results.stream().map(ClassificationService.Result::status)
                .collect(java.util.stream.Collectors.toSet()));
        assertEquals(Origin.AUTO, item().origin());
        assertTrue(worker.classifyPending(a).isEmpty());
    }
}
