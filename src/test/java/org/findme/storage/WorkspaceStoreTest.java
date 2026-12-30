package org.findme.storage;

import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;
import org.findme.scanner.FileMetadataReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.findme.access.AccessLevel.CONTENT;
import static org.findme.access.AccessLevel.METADATA;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceStoreTest {
    @TempDir
    Path temp;
    private ScanRepository repository;
    private WorkspaceStore store;
    private Path database;
    private ScanSource source;
    private long sourceId;
    private FileMetadata report;
    private long space;

    @BeforeEach
    void setUp() throws Exception {
        database = temp.resolve("个人库.db");
        repository = new ScanRepository(database);
        source = new ScanSource(Files.createDirectory(temp.resolve("作业")));
        sourceId = repository.saveProfile(0, "作业资料", source, false);
        report = FileMetadataReader.read(source, Files.writeString(source.root().resolve("周记's 报告.txt"), "初稿"));
        assertTrue(repository.replaceFiles(sourceId, List.of(report)));
        store = new WorkspaceStore(repository);
        space = store.create("  Java 课程  ").id();
    }

    @Test
    void batchSkipsStaleFilesAndUndoCannotTouchOlderOrReaddedLinks() throws Exception {
        var sub = Files.createDirectory(source.root().resolve("其他"));
        var other = FileMetadataReader.read(source, Files.writeString(sub.resolve(report.fileName()), "另一个"));
        var gone = FileMetadataReader.read(source, Files.writeString(sub.resolve("遗失.txt"), "删除前"));
        repository.replaceFiles(sourceId, List.of(report, other, gone));
        store.add(space, report);
        Files.delete(gone.path());
        var notified = new java.util.ArrayList<FileMetadata>();
        store.onAdded((id, file) -> notified.add(file));
        var batch = store.addBatch(space, null, List.of(report, other, other, gone));
        assertEquals(1, batch.added());
        assertEquals(2, batch.duplicates());
        assertEquals(1, batch.stale());
        assertEquals(List.of(other), notified);
        assertEquals(1, store.undo(batch));
        assertEquals(List.of(report), store.files(space));
        assertTrue(store.add(space, other));
        assertEquals(0, store.undo(batch));
        assertEquals(2, store.files(space).size());
        assertEquals("另一个", Files.readString(other.path()));
        assertThrows(IllegalArgumentException.class, () -> store.addBatch(0, "空工作区", List.of(gone)));
        assertEquals(1, store.list().size());
    }

    @Test
    void starsAndRecentOpensAreScopedToMembershipAndSurviveRestart() throws Exception {
        store.add(space, report);
        var other = store.addBatch(0, "答辩", List.of(report));
        store.star(new WorkspaceCatalog(repository).view(space).items().getFirst());
        store.opened(space, report);
        var catalog = new WorkspaceCatalog(new ScanRepository(database));
        var item = catalog.view(space).items().getFirst();
        assertTrue(item.starred());
        assertTrue(item.openedAt() >= item.addedAt() && item.addedAt() > 0);
        assertFalse(catalog.view(other.space()).items().getFirst().starred());
        assertEquals(0, catalog.view(other.space()).items().getFirst().openedAt());
        store.remove(space, report);
        store.add(space, report);
        assertFalse(catalog.view(space).items().getFirst().starred());
    }

    @Test
    void opensOldDatabaseWithoutClearingSourcesOrIndex() throws Exception {
        // 还原没有工作区表的库，保留既有的授权、扫描版本和文件记录。
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var sql = connection.createStatement()) {
            sql.executeUpdate("DROP TABLE workspace_files");
            sql.executeUpdate("DROP TABLE workspaces");
        }
        var versions = repository.versions();
        var upgraded = new ScanRepository(database);
        var spaces = new WorkspaceStore(upgraded);
        assertTrue(spaces.list().isEmpty());
        assertEquals(versions, upgraded.versions());
        assertEquals(List.of(report), upgraded.files(sourceId));
        assertTrue(spaces.add(spaces.create("新建").id(), report));
    }

    @Test
    void trimsValidatesAndRenamesWithoutLosingLinks() throws Exception {
        assertEquals("Java 课程", store.list().getFirst().name());
        var other = store.create("中文😀".repeat(13) + "稿");
        for (var invalid : List.of("", "  ", "题\n目", "a".repeat(41), "java 课程 ")) {
            assertThrows(IllegalArgumentException.class, () -> store.create(invalid));
            assertThrows(IllegalArgumentException.class, () -> store.rename(other.id(), invalid));
        }
        assertTrue(store.add(space, report));
        store.rename(space, " 新课题 ");
        var reopened = new WorkspaceStore(new ScanRepository(database));
        assertEquals(List.of(new WorkspaceStore.Workspace(space, "新课题"), other), reopened.list());
        assertEquals(List.of(report), reopened.files(space));
        assertThrows(UnsupportedOperationException.class, () -> reopened.files(space).clear());
    }

    @Test
    void allowsMultipleSpacesAndOnlyRemovesTheSelectedAssociation() throws Exception {
        var other = store.create("期末复习");
        assertTrue(store.add(space, report));
        assertFalse(store.add(space, report));
        assertTrue(store.add(other.id(), report));
        assertTrue(store.remove(space, report));
        assertFalse(store.remove(space, report));
        assertTrue(store.files(space).isEmpty());
        assertEquals(List.of(report), store.files(other.id()));
        store.delete(other.id());
        assertEquals("初稿", Files.readString(report.path()));
        assertEquals(List.of(report), repository.files(sourceId));
        assertNotEquals(other.id(), store.create(other.name()).id());
        assertThrows(IllegalArgumentException.class, () -> store.files(other.id()));
        assertThrows(IllegalArgumentException.class, () -> store.add(other.id(), report));
        assertThrows(IllegalArgumentException.class, () -> store.delete(other.id()));
        assertThrows(IllegalArgumentException.class, () -> store.rename(other.id(), "测试"));
    }

    @Test
    void keepsSameNamedFilesSeparateAndCascadesOnlyTheRevokedSource() throws Exception {
        var backup = new ScanSource(Files.createDirectory(temp.resolve("备份")));
        var copy = FileMetadataReader.read(backup, Files.copy(report.path(), backup.root().resolve(report.fileName())));
        long backupId = repository.saveSource(backup);
        repository.replaceFiles(backupId, List.of(copy));
        assertTrue(store.add(space, report));
        assertTrue(store.add(space, copy));
        assertEquals(Set.of(report, copy), Set.copyOf(store.files(space)));
        assertTrue(repository.revoke(sourceId));
        assertEquals(List.of(copy), store.files(space));
        assertThrows(IllegalArgumentException.class, () -> store.add(space, report));
        repository.replaceFiles(repository.saveSource(source), List.of(report));
        assertEquals(List.of(copy), store.files(space));
        assertTrue(Files.exists(report.path()));
    }

    @Test
    void pausesAndRestoresOnlyAfterRescanEvenAcrossRestart() throws Exception {
        store.add(space, report);
        long paused = repository.saveProfile(sourceId, "作业资料", source, true);
        assertTrue(store.files(space).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> store.add(space, report));
        var reopened = new ScanRepository(database);
        var spaces = new WorkspaceStore(reopened);
        long active = reopened.saveProfile(paused, "重新启用", source, false);
        assertTrue(spaces.files(space).isEmpty());
        assertTrue(reopened.replaceFiles(active, List.of(report)));
        assertEquals(List.of(report), spaces.files(space));
    }

    @Test
    void dropsExcludedReferencesButKeepsRemainingOnesAfterPolicyChange() throws Exception {
        var other = FileMetadataReader.read(source, Files.createFile(source.root().resolve("保留")));
        repository.replaceFiles(sourceId, List.of(report, other));
        store.add(space, report);
        store.add(space, other);
        var restricted = new ScanSource(source.root(), CONTENT, Map.of(), Set.of(Path.of(report.fileName())), true);
        long restrictedId = repository.saveProfile(sourceId, "作业资料", restricted, false);
        repository.replaceFiles(restrictedId, List.of(other));
        assertThrows(IllegalArgumentException.class, () -> store.add(space, report));
        assertEquals(List.of(other), store.files(space));
        long restored = repository.saveProfile(restrictedId, "作业资料", source, false);
        repository.replaceFiles(restored, List.of(report, other));
        assertEquals(List.of(other), store.files(space));
    }

    @Test
    void followsPublishedEditsAndRejectsStaleOrUnindexedSelections() throws Exception {
        store.add(space, report);
        var updated = FileMetadataReader.read(source, Files.writeString(report.path(), "新排版定稿"));
        assertTrue(store.files(space).isEmpty());
        assertThrows(IOException.class, () -> store.add(space, report));
        assertThrows(IllegalArgumentException.class, () -> store.add(space, updated));
        assertTrue(repository.publish(repository.prepareSnapshot(sourceId), List.of(updated), Set.of()));
        assertEquals(List.of(updated), store.files(space));
        assertThrows(IllegalArgumentException.class, () -> store.remove(space, report));
        assertTrue(repository.replaceFiles(sourceId, List.of(updated)));
        assertEquals(List.of(updated), store.files(space));
        Files.delete(report.path());
        assertTrue(store.files(space).isEmpty());
        assertThrows(IOException.class, () -> store.add(space, updated));
    }

    @Test
    void incrementalChecksOnlyPrunePathsWithinSuccessfulBranches() throws Exception {
        var folder = Files.createDirectories(source.root().resolve("初稿/图片"));
        var diagram = FileMetadataReader.read(source, Files.createFile(folder.resolve("配图")));
        repository.replaceFiles(sourceId, List.of(report, diagram));
        store.add(space, report);
        store.add(space, diagram);

        var failure = new ScanResult.Failure(folder.getParent(), "暂时不可访问");
        assertTrue(repository.publish(repository.prepareSnapshot(sourceId), List.of(),
                Set.of(report.path(), diagram.path()), Set.of(source.root()), List.of(failure)));
        assertTrue(store.files(space).isEmpty());
        // 后续只核对另一个文件。即便调用方没有带上之前的失败信息，也不应清理未扫描的分支。
        assertTrue(repository.publish(repository.prepareSnapshot(sourceId), List.of(report),
                Set.of(), Set.of(report.path()), List.of()));
        assertTrue(store.files(space).isEmpty());
        assertTrue(repository.publish(repository.prepareSnapshot(sourceId), List.of(diagram),
                Set.of(), Set.of(folder), List.of()));
        assertEquals(List.of(diagram), store.files(space));
    }

    @Test
    void doesNotBindNewFilesToPreviouslyRemovedPathsAfterFullOrIncrementalPublication() throws Exception {
        store.add(space, report);
        assertTrue(repository.publish(repository.prepareSnapshot(sourceId), List.of(), Set.of(report.path())));
        repository.replaceFiles(sourceId, List.of(report));
        assertTrue(store.files(space).isEmpty());
        assertTrue(store.add(space, report));
        repository.replaceFiles(sourceId, List.of());
        repository.replaceFiles(sourceId, List.of(report));
        assertTrue(store.files(space).isEmpty());
    }

    @Test
    void preservesAssociationsWhenIndexChangesRollBackOrAreOutdated() throws Exception {
        store.add(space, report);
        var stale = repository.prepareSnapshot(sourceId);
        assertThrows(SQLException.class, () -> repository.replaceFiles(sourceId, List.of(report, report)));
        assertEquals(List.of(report), store.files(space));
        repository.replaceFiles(sourceId, List.of(report));
        assertFalse(repository.publish(stale, List.of(), Set.of(report.path())));
        assertEquals(List.of(report), store.files(space));
    }

    @Test
    void rejectsOutsideUnindexedAndNonNormalizedPaths() throws Exception {
        var outside = new ScanSource(temp, METADATA, Map.of(), Set.of(), true);
        var foreign = FileMetadataReader.read(outside, Files.createFile(temp.resolve("未授权")));
        var extra = FileMetadataReader.read(source, Files.createFile(source.root().resolve("未扫描")));
        var wrongPath = FileMetadata.of(source.root().resolve("层/../" + report.fileName()),
                report.sizeBytes(), report.creationTime(), report.lastModifiedTime());
        for (var invalid : List.of(foreign, extra, wrongPath)) {
            assertThrows(IllegalArgumentException.class, () -> store.add(space, invalid));
        }
        assertTrue(store.files(space).isEmpty());
    }
}
