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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    void combinesNameTypeByteRangeAndModificationTime() throws Exception {
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        Instant end = start.plusSeconds(86400);
        var first = FileMetadata.of(root.resolve("实验.TXT"), 5, start, start);
        var last = FileMetadata.of(root.resolve("实验.pdf"), 8, start, end.minusMillis(1));
        var other = FileMetadata.of(root.resolve("README"), 7, start, start);
        repository.replaceFiles(id, List.of(first, last, other,
                FileMetadata.of(root.resolve("实验.docx"), 7, start, start),
                FileMetadata.of(root.resolve("旧实验.txt"), 7, start, start.minusSeconds(1)),
                FileMetadata.of(root.resolve("新实验.txt"), 7, start, end),
                FileMetadata.of(root.resolve("小实验.pdf"), 4, start, start),
                FileMetadata.of(root.resolve("大实验.pdf"), 9, start, start)));
        var filter = new SearchFilter(Set.of(" .tXt ", "PDF"), 5, 8, start, end);
        assertEquals(List.of(last, first), search.byName("实验", filter));
        assertEquals(List.of(first), search.byName("TXT", filter));
        assertEquals(List.of(other), search.byName("", new SearchFilter(Set.of(""), 7, 7, start, null)));
        assertEquals(1, search.byName("", new SearchFilter(Set.of(), 0, 9, null, start)).size());
    }

    @Test
    void rejectsImpossibleFilters() {
        assertThrows(IllegalArgumentException.class, () -> new SearchFilter(Set.of(), -1, 5, null, null));
        assertThrows(IllegalArgumentException.class, () -> new SearchFilter(Set.of(), 6, 5, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new SearchFilter(Set.of(), 0, 1, Instant.EPOCH, Instant.EPOCH));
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
