package org.findme.service;

import org.findme.search.DuplicateFinder;
import org.findme.search.ParagraphHit;
import org.findme.search.SearchFilter;
import org.findme.search.VersionFinder;
import org.findme.storage.WorkspaceStore;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import static org.findme.service.LibrarySearch.Scope.ALL;
import static org.findme.service.LibrarySearch.Scope.CONTENT;
import static org.findme.service.LibrarySearch.Scope.NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DemoLibraryTest {
    @Test
    void combinedSearchRequiresNameContentTypeAndDate() throws Exception {
        try (var library = DemoLibrary.open()) {
            var recent = library.search("线程池", CONTENT, SearchFilter.recent("txt", 14, 0, Long.MAX_VALUE), "", "实验报告");
            assertEquals(List.of("课程资料/定稿", "课程资料/初稿"),
                    recent.stream().map(LibrarySearch.Result::folder).toList());
            assertTrue(recent.stream().allMatch(item -> !item.hits().isEmpty()));
            assertEquals(1, library.search("线程池", CONTENT, SearchFilter.recent("txt", 2, 0, Long.MAX_VALUE), "", "实验报告").size());
            assertTrue(library.search("线程池", CONTENT, SearchFilter.recent("pdf", 14, 0, Long.MAX_VALUE), "", "实验报告").isEmpty());
            assertTrue(library.search("仅授权", CONTENT, SearchFilter.ALL, "", "实验报告").isEmpty());
        }
    }

    @Test
    void keepsSameNamesButNeverExposesTheArchivedBody() throws Exception {
        try (var library = DemoLibrary.open()) {
            var names = library.search("实验报告", NAME, SearchFilter.ALL, "");
            assertEquals(List.of("课程资料/定稿", "课程资料/初稿", "课程资料/归档"),
                    names.stream().map(LibrarySearch.Result::folder).toList());
            assertTrue(names.stream().allMatch(result -> result.hits().isEmpty()));
            assertTrue(library.search("仅授权", ALL, SearchFilter.ALL, "").isEmpty());
            assertTrue(library.search("", NAME, SearchFilter.ALL, "../课程资料").isEmpty());
            var matches = library.search("线程池 复用", CONTENT, SearchFilter.ALL, "课程资料");
            assertEquals(1, matches.size());
            assertEquals("课程资料/定稿", matches.getFirst().folder());
            assertEquals(2, matches.getFirst().hits().getFirst().number());
        }
    }

    @Test
    void combinesNameAndBodyOncePerFileAndGroupsParagraphsInOrder() throws Exception {
        try (var library = DemoLibrary.open()) {
            var rows = library.search("线程池", CONTENT, SearchFilter.ALL, "");
            assertEquals(List.of("课程资料", "课程资料/定稿", "我的笔记", "课程资料/初稿", "参考文献"),
                    rows.stream().map(LibrarySearch.Result::folder).toList());
            assertEquals("docx", rows.getFirst().file().extension());
            assertEquals(List.of(2, 4, 5),
                    rows.getFirst().hits().stream().map(ParagraphHit::number).toList());
            assertEquals(rows, library.search("线程池", ALL, SearchFilter.ALL, ""));
            assertEquals(1, library.search("线程池", NAME, SearchFilter.ALL, "").size());
            assertEquals(10, library.search("　 ", CONTENT, SearchFilter.ALL, "").size());
        }
    }

    @Test
    void separatesCopiesFromDraftsAndKeepsWorkspaceInTemporaryLibrary() throws Exception {
        try (var demo = DemoLibrary.open()) {
            var files = demo.search("课程设计", ALL, SearchFilter.ALL, "").stream()
                    .map(LibrarySearch.Result::file).toList();
            assertEquals(3, files.size());
            var repository = demo.repository();
            var copies = new DuplicateFinder(repository, () -> false).find(files);
            assertEquals(1, copies.groups().size());
            assertEquals(Set.of(files.getFirst(), files.get(1)), Set.copyOf(copies.groups().getFirst()));
            var versions = new VersionFinder(repository, () -> false).find(files.getFirst(), files);
            assertEquals(1, versions.copies());
            assertEquals(List.of(files.getLast()), versions.matches().stream().map(VersionFinder.Match::file).toList());
            var store = new WorkspaceStore(repository);
            long id = store.create("本周待交").id();
            assertTrue(store.add(id, files.getFirst()));
            assertEquals(List.of(files.getFirst()), store.files(id));
        }
        try (var next = DemoLibrary.open()) {
            assertTrue(new WorkspaceStore(next.repository()).list().isEmpty());
        }
    }

    @Test
    void filtersByLocationTypeDateAndSizeAndRemovesTheSessionDirectory() throws Exception {
        Path session;
        try (var library = DemoLibrary.open()) {
            var lastWeek = new SearchFilter(Set.of("TXT"), 1, 1024,
                    Instant.now().minus(7, ChronoUnit.DAYS), null);
            var recent = library.search("线程池", CONTENT, lastWeek, "");
            assertEquals(List.of("课程资料/定稿", "我的笔记", "课程资料/初稿"),
                    recent.stream().map(LibrarySearch.Result::folder).toList());
            assertEquals(2, library.search("线程池", CONTENT, lastWeek, "课程资料").size());
            var large = new SearchFilter(Set.of(), 1024 * 1024, Long.MAX_VALUE, null, null);
            assertTrue(library.search("", ALL, large, "").isEmpty());
            var references = library.search("executor", CONTENT, SearchFilter.ALL, "参考文献");
            assertEquals(1, references.size());
            Path pdf = references.getFirst().file().path();
            assertTrue(pdf.endsWith("Java Executor Guide.pdf"));
            session = pdf.getParent().getParent().getParent();
            assertTrue(Files.exists(session.resolve("index.db")));
        }
        assertTrue(Files.notExists(session));
    }
}
