package org.findme.storage;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncrementalSnapshotTest {
    @TempDir Path temp;
    private Path database;
    private Path root;
    private ScanRepository repository;
    private ScanSource source;
    private long id;

    @BeforeEach
    void prepare() throws Exception {
        database = temp.resolve("资料库.db");
        root = Files.createDirectory(temp.resolve("课程资料"));
        source = new ScanSource(root, AccessLevel.METADATA, Map.of(), Set.of(Path.of("排除")), true);
        repository = new ScanRepository(database);
        id = repository.saveSource(source);
    }

    private FileMetadata file(String path, long size) {
        return FileMetadata.of(root.resolve(path), size, Instant.EPOCH, Instant.EPOCH);
    }

    @Test
    void onlyPublishedVersionsAreVisibleAndDiscardedCandidatesCannotReturn() throws Exception {
        var first = repository.prepareSnapshot(id);
        assertTrue(first.previous().isEmpty());
        assertTrue(first.isCurrent());
        assertTrue(repository.snapshot(id).isEmpty());
        assertTrue(repository.publish(first, List.of(file("作业", 1)), Set.of()));
        assertFalse(repository.publish(first, List.of(), Set.of()));
        first.cleanupIfObsolete();
        assertTrue(first.isCurrent());

        var next = repository.prepareSnapshot(id);
        assertNotEquals(first.directory(), next.directory());
        assertEquals(first.directory(), next.previous().orElseThrow().directory());
        Files.createDirectory(next.directory());
        assertTrue(next.isCurrent());
        next.cleanupIfObsolete();
        assertTrue(Files.notExists(next.directory()));
        assertFalse(next.isCurrent());
        assertFalse(repository.publish(next, List.of(), Set.of(root.resolve("作业"))));
        assertEquals(first.directory(), repository.snapshot(id).orElseThrow().directory());
        assertEquals(List.of(file("作业", 1)), repository.files(id));
    }

    @Test
    void publishesAddEditRemoveAndCaseRenameWithoutRewritingUnchangedRows() throws Exception {
        var unchanged = file("保留", 1);
        var old = file("Note.txt", 2);
        var removed = file("移除", 3);
        repository.replaceFiles(id, List.of(unchanged, old, removed, file("作业", 4)));
        var next = repository.prepareSnapshot(id);
        var previous = next.previous().orElseThrow();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database);
             var sql = db.createStatement()) {
            for (String operation : List.of("DELETE", "UPDATE")) {
                sql.executeUpdate("CREATE TRIGGER forbid_" + operation + " BEFORE " + operation
                        + " ON indexed_files WHEN OLD.path = '保留' BEGIN SELECT RAISE(ABORT, '误改'); END");
            }
        }
        var renamed = file("note.txt", 2);
        var edited = file("作业", 5);
        var added = file("新文件", 6);
        assertTrue(repository.publish(next, List.of(added, edited, renamed), Set.of(old.path(), removed.path())));
        assertFalse(previous.isCurrent());
        assertTrue(next.isCurrent());
        var reopened = new ScanRepository(database);
        assertEquals(next.directory(), reopened.snapshot(id).orElseThrow().directory());
        assertEquals(Set.of(added, edited, renamed, unchanged), Set.copyOf(reopened.files(id)));
    }

    @Test
    void errorsRollBackRemovalsAndVersionSwitch() throws Exception {
        var kept = file("初稿", 1);
        repository.replaceFiles(id, List.of(kept));
        var before = repository.versions();
        var next = repository.prepareSnapshot(id);
        for (var denied : List.of(file("排除/笔记", 2), file("../越界", 3))) {
            assertThrows(IllegalArgumentException.class,
                    () -> repository.publish(next, List.of(denied), Set.of(kept.path())));
            assertThrows(IllegalArgumentException.class,
                    () -> repository.publish(next, List.of(), Set.of(denied.path())));
        }
        assertThrows(SQLException.class, () -> repository.publish(next,
                List.of(file("定稿", 4), file("非法大小", -1)), Set.of(kept.path())));
        assertEquals(before, repository.versions());
        assertEquals(List.of(kept), repository.files(id));
    }

    @Test
    void onlyOneWriterCanPublishAgainstTheSameBase() throws Exception {
        var one = repository.prepareSnapshot(id);
        var two = repository.prepareSnapshot(id);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> repository.publish(one, List.of(file("甲", 1)), Set.of()));
            var second = pool.submit(() -> repository.publish(two, List.of(file("乙", 2)), Set.of()));
            assertNotEquals(first.get(), second.get());
            assertEquals(first.get(), one.isCurrent());
            assertEquals(second.get(), two.isCurrent());
            assertEquals(List.of(first.get() ? file("甲", 1) : file("乙", 2)), repository.files(id));
        }
        var delayed = repository.prepareSnapshot(id);
        repository.replaceFiles(id, List.of());
        assertFalse(delayed.isCurrent());
        assertFalse(repository.publish(delayed, List.of(file("过期", 3)), Set.of()));
        assertTrue(repository.files(id).isEmpty());
    }

    @Test
    void revokedOrPausedSourceCannotPublishEvenBeforeTheFirstScan() throws Exception {
        var pending = repository.prepareSnapshot(id);
        var other = new ScanRepository(temp.resolve("其它.db"));
        assertEquals(id, other.saveSource(source));
        assertFalse(other.publish(pending, List.of(), Set.of()));
        repository.revoke(id);
        assertFalse(pending.isCurrent());
        assertFalse(repository.publish(pending, List.of(file("迟到", 1)), Set.of()));
        assertThrows(CancellationException.class, () -> repository.prepareSnapshot(id));
        long paused = repository.saveProfile(0, "课程", source, true);
        assertThrows(CancellationException.class, () -> repository.prepareSnapshot(paused));
    }
}
