package org.findme.service;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.search.ParagraphHit;
import org.findme.search.SearchFilter;
import org.findme.search.SearchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.findme.service.LibrarySearch.Scope.ALL;
import static org.findme.service.LibrarySearch.Scope.CONTENT;
import static org.findme.service.LibrarySearch.Scope.NAME;
import static org.junit.jupiter.api.Assertions.*;

class LargeSearchTest {
    @TempDir Path temp;
    private static final Instant START = Instant.parse("2026-12-20T12:00:00Z");

    // 仅构造文件信息，在临时库验证大列表，不需要在磁盘上创建几千份文档。
    private long seed(LocalLibrary library) throws Exception {
        var root = Files.createDirectory(temp.resolve("作业"));
        long id = library.add("实验", new ScanSource(root));
        var files = new ArrayList<FileMetadata>();
        for (int i = 0; i < 2048; i++) {
            var name = "第" + (i % 8) + "组/报告" + i + (i % 2 == 0 ? ".TXT" : ".pdf");
            files.add(FileMetadata.of(root.resolve(name), i, START, START.plusSeconds(i / 4)));
        }
        assertTrue(library.repository().replaceFiles(id, files));
        return id;
    }

    @Test
    void filtersAcrossBatchesAndKeepsTheSameOrderInBothScopes() throws Exception {
        try (var library = new LocalLibrary(temp.resolve("data/library.db"))) {
            seed(library);
            var all = LibrarySearch.personal(library, "", ALL, SearchFilter.ALL, "");
            assertEquals(2048, all.size());
            assertThrows(UnsupportedOperationException.class, all::clear);
            var filter = new SearchFilter(Set.of("txt"), 128, 150, START.plusSeconds(33), START.plusSeconds(35));
            var expected = List.of("报告136.TXT", "报告138.TXT", "报告132.TXT", "报告134.TXT");
            for (var scope : List.of(ALL, NAME)) {
                var rows = LibrarySearch.personal(library, "报告　.txT", scope, filter, "实验");
                assertEquals(expected, rows.stream().map(row -> row.file().fileName()).toList());
                assertEquals("实验/第0组", rows.getFirst().folder());
                assertTrue(rows.stream().allMatch(row -> row.hits().isEmpty()));
            }
        }
    }

    @Test
    void cancellationStopsTheDatabaseLoopAndLeavesFollowingSearchUsable() throws Exception {
        try (var library = new LocalLibrary(temp.resolve("data/library.db"))) {
            long id = seed(library);
            var visited = new AtomicInteger();
            assertThrows(CancellationException.class, () -> library.repository().files(id, name -> {
                visited.incrementAndGet();
                return true;
            }, () -> visited.get() >= 128));
            assertTrue(visited.get() >= 128 && visited.get() < 2048);
            var checks = new AtomicInteger();
            assertThrows(CancellationException.class, () -> LibrarySearch.personal(library, "报告", ALL,
                    SearchFilter.ALL, "", () -> checks.incrementAndGet() > 5));
            assertEquals(1, LibrarySearch.personal(library, "报告2047", NAME, SearchFilter.ALL, "").size());
        }
    }

    @Test
    void mergesNameAndParagraphMatchesOnceAndPreservesParagraphOrder() throws Exception {
        var root = Files.createDirectory(temp.resolve("笔记"));
        var both = Files.writeString(root.resolve("A[1].txt"), "a[1] 第一段\n另一段\nA[1] 第三段");
        var body = Files.writeString(root.resolve("B.txt"), "a[1] 仅正文");
        var name = Files.writeString(root.resolve("A[1].log"), "仅名称");
        for (Path path : List.of(both, body, name)) Files.setLastModifiedTime(path, FileTime.from(START));
        try (var library = new LocalLibrary(temp.resolve("data/library.db"))) {
            long id = library.add("笔记", new ScanSource(root, AccessLevel.CONTENT, Map.of(), Set.of(), true));
            library.refresh(id, ignored -> {});
            var rows = LibrarySearch.personal(library, "A[1]", ALL, SearchFilter.ALL, "");
            assertEquals(List.of(name, both, body), rows.stream().map(row -> row.file().path()).toList());
            assertTrue(rows.getFirst().hits().isEmpty());
            assertEquals(List.of(1, 3), rows.get(1).hits().stream().map(ParagraphHit::number).toList());
            assertThrows(UnsupportedOperationException.class, rows.get(1).hits()::clear);
            assertEquals(2, LibrarySearch.personal(library, "a[1]", CONTENT, SearchFilter.ALL, "").size());
            assertEquals(2, LibrarySearch.personal(library, "a[1]", NAME, SearchFilter.ALL, "").size());
            var search = new SearchService(library.repository());
            assertEquals(1, search.byContent("a[1]", "B.txt", SearchFilter.ALL).size());
        }
    }

    @Test
    void replacingTheIndexOrChangingPermissionInvalidatesOldNameAndBodyMatches() throws Exception {
        var root = Files.createDirectory(temp.resolve("课程资料"));
        var old = Files.writeString(root.resolve("旧版.txt"), "旧版文字");
        try (var library = new LocalLibrary(temp.resolve("data/library.db"))) {
            long id = library.add("课程", new ScanSource(root, AccessLevel.CONTENT, Map.of(), Set.of(), true));
            library.refresh(id, ignored -> {});
            var search = new SearchService(library.repository(), Set.of(id));
            var first = search.matchingFiles("旧版", SearchFilter.ALL, true);
            assertEquals(1, first.getFirst().hits().size());
            Files.delete(old);
            Files.writeString(root.resolve("新版.txt"), "新版文字");
            library.refresh(id, ignored -> {});
            assertTrue(search.matchingFiles("旧版", SearchFilter.ALL, true).isEmpty());
            assertEquals(1, search.matchingFiles("新版", SearchFilter.ALL, false).size());
            long metadata = library.edit(id, "课程", new ScanSource(root));
            library.refresh(metadata, ignored -> {});
            assertTrue(search.matchingFiles("新版", SearchFilter.ALL, true).isEmpty());
            var current = LibrarySearch.personal(library, "新版", ALL, SearchFilter.ALL, "");
            assertEquals(1, current.size());
            assertTrue(current.getFirst().hits().isEmpty());
        }
    }
}
