package org.findme.search;

import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.DirectoryScanner;
import org.findme.storage.ScanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchServiceTest {
    @TempDir Path temp;
    private ScanRepository repository;
    private SearchService search;
    private Path root;
    private long id;

    @BeforeEach
    void setUp() throws Exception {
        root = Files.createDirectory(temp.resolve("课程"));
        Files.createFile(root.resolve("Java实验报告.DOCX"));
        Files.createFile(root.resolve("java笔记.txt"));
        Files.createFile(Files.createDirectory(root.resolve("实验")).resolve("报告.pdf"));
        Files.createFile(root.resolve("记录[1].log"));
        repository = new ScanRepository(temp.resolve("files.db"));
        var source = new ScanSource(root);
        id = repository.saveSource(source);
        repository.replaceFiles(id, DirectoryScanner.scan(source).files());
        search = new SearchService(repository);
    }

    @Test
    void matchesAllLiteralTermsInTheFileNameOnly() throws Exception {
        assertEquals(2, search.byName("JAVA").size());
        assertEquals("Java实验报告.DOCX", search.byName(" 报告　实验  ").getFirst().fileName());
        assertEquals(1, search.byName("实验 报告").size());
        assertEquals(1, search.byName("[1].").size());
        assertTrue(search.byName(".*").isEmpty());
        assertEquals(4, search.byName("   ").size());
    }

    @Test
    void keepsSameNamesAcrossSourcesAndDropsRevokedResults() throws Exception {
        Path other = Files.createDirectory(temp.resolve("归档"));
        Path old = Files.createFile(other.resolve("java笔记.txt"));
        Files.setLastModifiedTime(old, FileTime.from(Instant.EPOCH));
        var source = new ScanSource(other);
        repository.replaceFiles(repository.saveSource(source), DirectoryScanner.scan(source).files());

        assertEquals(List.of(root.resolve("java笔记.txt"), old),
                search.byName("笔记").stream().map(FileMetadata::path).toList());
        repository.revoke(id);
        assertEquals(List.of(old), search.byName("").stream().map(FileMetadata::path).toList());
    }
}
