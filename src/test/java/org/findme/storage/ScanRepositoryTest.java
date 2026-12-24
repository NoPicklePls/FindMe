package org.findme.storage;

import org.findme.access.ScanSource;
import org.findme.scanner.DirectoryScanner;
import org.findme.scanner.FileMetadataReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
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

class ScanRepositoryTest {
    @TempDir
    Path tempDir;
    private Path database;
    private Path root;
    private ScanSource source;
    private ScanRepository repository;

    @BeforeEach
    void setUp() throws Exception {
        database = tempDir.resolve("扫描记录.db");
        root = Files.createDirectory(tempDir.resolve("课程 资料"));
        source = new ScanSource(root);
        repository = new ScanRepository(database);
    }

    @Test
    void reopensWithSameRulesIdAndSnapshot() throws Exception {
        var configured = new ScanSource(root, CONTENT, Map.of(Path.of("Java/草稿"), METADATA),
                Set.of(Path.of("私人"), Path.of("成绩单.xlsx")), false);
        Files.writeString(root.resolve("Java's 报告.TXT"), "示例");
        long id = repository.saveSource(configured);
        var snapshot = DirectoryScanner.scan(configured).files();
        assertTrue(repository.replaceFiles(id, snapshot));

        var reopened = new ScanRepository(database);
        assertEquals(Map.of(id, configured), reopened.sources());
        assertEquals(id, reopened.saveSource(configured));
        assertEquals(snapshot, reopened.files(id));
    }

    @Test
    void rescanUpdatesOnlyOneSourceAndKeepsDistinctPaths() throws Exception {
        var other = new ScanSource(Files.createDirectory(tempDir.resolve("课程 资料备份")));
        Files.createFile(other.root().resolve("报告.txt"));
        long otherId = repository.saveSource(other);
        var otherFiles = DirectoryScanner.scan(other).files();
        assertTrue(repository.replaceFiles(otherId, otherFiles));

        long id = repository.saveSource(source);
        Path changed = Files.createFile(root.resolve("报告.txt"));
        Path removed = Files.createFile(root.resolve("旧文件"));
        assertTrue(repository.replaceFiles(id, DirectoryScanner.scan(source).files()));
        Files.writeString(changed, "新内容");
        Files.delete(removed);
        Files.createFile(Files.createDirectory(root.resolve("初稿")).resolve("报告.txt"));

        var updated = DirectoryScanner.scan(source).files();
        assertTrue(repository.replaceFiles(id, updated));
        assertEquals(2, repository.files(id).size());
        assertEquals(Set.copyOf(updated), Set.copyOf(repository.files(id)));
        assertEquals(otherFiles, repository.files(otherId));
    }

    @Test
    void rescanningAnEmptySourceRemovesItsLastFile() throws Exception {
        long id = repository.saveSource(source);
        Path file = Files.createFile(root.resolve("最后一个文件"));
        assertTrue(repository.replaceFiles(id, DirectoryScanner.scan(source).files()));

        Files.delete(file);
        assertTrue(repository.replaceFiles(id, DirectoryScanner.scan(source).files()));
        assertTrue(new ScanRepository(database).files(id).isEmpty());
    }

    @Test
    void duplicatePathRollsBackTheWholeReplacement() throws Exception {
        long id = repository.saveSource(source);
        Files.createFile(root.resolve("原文件"));
        var previous = DirectoryScanner.scan(source).files();
        assertTrue(repository.replaceFiles(id, previous));
        var item = FileMetadataReader.read(source, Files.createFile(root.resolve("新文件")));

        assertThrows(SQLException.class, () -> repository.replaceFiles(id, List.of(item, item)));
        assertEquals(previous, repository.files(id));
    }

    @Test
    void preventsOverlappingRootsInEitherOrder() throws Exception {
        Path parent = Files.createDirectory(tempDir.resolve("上级"));
        Path child = Files.createDirectory(root.resolve("私人"));
        var restricted = new ScanSource(root, METADATA, Map.of(), Set.of(Path.of("私人")), true);
        repository.saveSource(restricted);
        assertThrows(IllegalArgumentException.class, () -> repository.saveSource(new ScanSource(child)));

        repository.saveSource(new ScanSource(Files.createDirectory(parent.resolve("已授权"))));
        assertThrows(IllegalArgumentException.class, () -> repository.saveSource(new ScanSource(parent)));
        assertEquals(2, repository.sources().size());
    }

    @Test
    void rejectsExcludedAndForeignRowsWithoutLosingPreviousSnapshot() throws Exception {
        var restricted = new ScanSource(root, METADATA, Map.of(), Set.of(Path.of("私人.txt")), true);
        long id = repository.saveSource(restricted);
        var allowed = FileMetadataReader.read(source, Files.createFile(root.resolve("公开.txt")));
        assertTrue(repository.replaceFiles(id, List.of(allowed)));

        var excluded = FileMetadataReader.read(source, Files.createFile(root.resolve("私人.txt")));
        var other = new ScanSource(Files.createDirectory(tempDir.resolve("其他")));
        var foreign = FileMetadataReader.read(other, Files.createFile(other.root().resolve("外部.txt")));
        for (var invalid : List.of(excluded, foreign)) {
            assertThrows(IllegalArgumentException.class, () -> repository.replaceFiles(id, List.of(invalid)));
            assertEquals(List.of(allowed), repository.files(id));
        }
    }

    @Test
    void changedRulesInvalidateOldIdAndRejectLateWrites() throws Exception {
        long oldId = repository.saveSource(source);
        Files.createFile(root.resolve("私人.txt"));
        var previous = DirectoryScanner.scan(source).files();
        assertTrue(repository.replaceFiles(oldId, previous));

        var restricted = new ScanSource(root, METADATA, Map.of(), Set.of(Path.of("私人.txt")), true);
        long newId = repository.saveSource(restricted);
        assertNotEquals(oldId, newId);
        assertEquals(Map.of(newId, restricted), repository.sources());
        assertFalse(repository.replaceFiles(oldId, previous));
        assertTrue(repository.files(oldId).isEmpty());
        assertTrue(repository.files(newId).isEmpty());
    }
}
