package org.findme.search;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.DirectoryScanner;
import org.findme.storage.ScanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class ContentSearchTest {
    @TempDir Path temp;
    private Path root;
    private Path report;
    private ScanSource source;
    private ScanRepository repository;
    private SearchService search;
    private long id;

    @BeforeEach
    void prepare() throws Exception {
        root = Files.createDirectory(temp.resolve("课程"));
        Path folder = Files.createDirectory(root.resolve("公开"));
        report = Files.writeString(folder.resolve("报告.TXT"), "第一段 Java\n\n线程池[1].*📄 结果\nJava 线程管理");
        Files.writeString(folder.resolve("排除.txt"), "线程池");
        Files.writeString(folder.resolve("未知.md"), "线程池");
        Files.createFile(folder.resolve("空.txt"));
        Files.writeString(root.resolve("仅属性.txt"), "线程池");
        source = new ScanSource(root, AccessLevel.METADATA, Map.of(Path.of("公开"), AccessLevel.CONTENT),
                Set.of(Path.of("公开", "排除.txt")), true);
        repository = new ScanRepository(temp.resolve("index.db"));
        search = new SearchService(repository);
        id = repository.saveSource(source);
        repository.replaceFiles(id, DirectoryScanner.scan(source).files());
    }

    @Test
    void onlyIndexesGrantedDocumentsAndMatchesLiteralTermsWithinOneParagraph() throws Exception {
        assertTrue(search.byContent("线程池").isEmpty());
        assertEquals(new IndexReport(1, 3, 3, List.of()), search.rebuild(id));
        assertEquals(4, search.byName("").size());
        var hits = search.byContent("池 结果 [1].*📄");
        assertEquals(1, hits.size());
        assertEquals(2, hits.getFirst().number());
        assertEquals(report, hits.getFirst().file().path());
        assertEquals(2, search.byContent("JAVA").size());
        assertTrue(search.byContent("Java 线程池").isEmpty());
        assertTrue(search.byContent("线池").isEmpty());
        assertTrue(search.byContent("  ").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> search.byContent("字".repeat(257)));
    }

    @Test
    void combinesFileRestrictionsWithBodyAndKeepsAllResultPages() throws Exception {
        Files.writeString(report.resolveSibling("笔记.txt"), "线程池\n".repeat(140));
        repository.replaceFiles(id, DirectoryScanner.scan(source).files());
        search.rebuild(id);
        assertEquals(141, search.byContent("线程池").size());
        var text = new SearchFilter(Set.of(".TXT"), 0, Long.MAX_VALUE, null, null);
        var hits = search.byContent("线程池", "笔记", text);
        assertEquals(140, hits.size());
        assertEquals(140, hits.getLast().number());
        assertTrue(search.byContent("线程池", "报告", new SearchFilter(Set.of(), 0, 1, null, null)).isEmpty());
        assertTrue(search.byContent("线程池", "", new SearchFilter(Set.of("pdf"), 0, 5000, null, null)).isEmpty());
    }

    @Test
    void hidesStaleFilesAndReplacesAllParagraphsAfterRescan() throws Exception {
        search.rebuild(id);
        var old = repository.snapshot(id).orElseThrow();
        Files.writeString(report, "新的实验记录");
        assertTrue(search.byContent("线程池").isEmpty());
        repository.replaceFiles(id, DirectoryScanner.scan(source).files());
        assertFalse(old.isCurrent());
        assertFalse(Files.exists(old.directory()));
        assertTrue(search.byContent("新的").isEmpty());
        search.rebuild(id);
        search.rebuild(id);
        assertEquals(1, search.byContent("新的").size());
        Files.delete(report);
        assertTrue(search.byContent("新的").isEmpty());
        assertEquals(1, search.rebuild(id).failures().size());
    }

    @Test
    void survivesRollbackButAnEmptyScanOrPermissionChangeInvalidatesOldIndex() throws Exception {
        search.rebuild(id);
        var old = repository.snapshot(id).orElseThrow();
        var duplicate = repository.files(id).getFirst();
        assertThrows(SQLException.class, () -> repository.replaceFiles(id, List.of(duplicate, duplicate)));
        assertTrue(old.isCurrent());
        assertEquals(1, search.byContent("线程池").size());

        repository.replaceFiles(id, List.of());
        assertTrue(search.byContent("线程池").isEmpty());
        assertFalse(Files.exists(old.directory()));
        repository.replaceFiles(id, DirectoryScanner.scan(source).files());
        search.rebuild(id);
        var version = repository.snapshot(id).orElseThrow();
        long replacement = repository.saveSource(new ScanSource(root));
        assertNotEquals(id, replacement);
        assertFalse(Files.exists(version.directory()));
        assertTrue(search.byContent("线程池").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> search.rebuild(id));
        assertThrows(IllegalArgumentException.class, () -> search.rebuild(replacement));
    }

    @Test
    void discardsEarlierResultsWhenSourcesChangeDuringALaterQuery() throws Exception {
        var other = new ScanSource(Files.createDirectory(temp.resolve("其他")));
        long otherId = repository.saveSource(other);
        var start = repository.versions();
        var collected = Map.of(id, List.of("旧段落"), otherId, List.of("仍可展示"));
        repository.replaceFiles(id, List.of());
        assertEquals(List.of("仍可展示"), search.currentResults(start, collected, Comparator.naturalOrder()));
        repository.revoke(otherId);
        assertTrue(search.currentResults(start, collected, Comparator.naturalOrder()).isEmpty());
    }

    @Test
    void revocationDiscardsOnlyItsOwnIndexAndRejectsLateJobs() throws Exception {
        Path other = Files.createDirectory(temp.resolve("归档"));
        Files.writeString(other.resolve("报告.TXT"), "线程池");
        var second = new ScanSource(other, AccessLevel.CONTENT, Map.of(), Set.of(), true);
        long otherId = repository.saveSource(second);
        repository.replaceFiles(otherId, DirectoryScanner.scan(second).files());
        search.rebuild(otherId);
        search.rebuild(id);
        assertEquals(2, search.byContent("线程池").size());
        var old = repository.snapshot(id).orElseThrow();
        var oldFiles = repository.files(id);
        repository.revoke(id);
        assertThrows(CancellationException.class, () -> ParagraphIndex.rebuild(old, source, oldFiles));
        assertFalse(Files.exists(old.directory()));
        assertTrue(Files.exists(report));
        assertEquals(List.of(other.resolve("报告.TXT")),
                search.byContent("线程池").stream().map(hit -> hit.file().path()).toList());
    }
}
