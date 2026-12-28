package org.findme.desktop;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.search.SearchFilter;
import org.findme.search.SearchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.findme.desktop.LibrarySearch.Scope.ALL;
import static org.findme.desktop.LibrarySearch.Scope.CONTENT;
import static org.findme.desktop.LibrarySearch.Scope.NAME;
import static org.junit.jupiter.api.Assertions.*;

class LibrarySearchTest {
    @TempDir Path temp;

    @Test
    void realResultsRespectLocationAndPermissionsAfterReopen() throws Exception {
        var db = temp.resolve("data/index.db");
        var reports = Files.createDirectory(temp.resolve("实验"));
        var notes = Files.createDirectory(temp.resolve("笔记"));
        var nested = Files.createDirectory(reports.resolve("定稿"));
        Files.writeString(nested.resolve("报告.txt"), "并发实验\n并发与锁");
        Files.writeString(notes.resolve("报告.txt"), "仅授权文件名");
        Files.writeString(notes.resolve("README"), "并发");
        long a;
        long b;
        try (var library = new LocalLibrary(db)) {
            a = library.add("课程", new ScanSource(reports, AccessLevel.METADATA,
                    Map.of(Path.of("定稿"), AccessLevel.CONTENT), Set.of(), true));
            b = library.add("归档", new ScanSource(notes));
            library.refresh(a, progress -> {});
            library.refresh(b, progress -> {});
        }

        try (var library = new LocalLibrary(db)) {
            var hits = LibrarySearch.personal(library, "并发", ALL, SearchFilter.ALL, "");
            assertEquals(1, hits.size());
            assertEquals(2, hits.getFirst().hits().size());
            assertEquals("课程/定稿", hits.getFirst().folder());
            assertEquals(hits, LibrarySearch.personal(library, "并发", CONTENT,
                    SearchFilter.ALL, "", "报告", () -> false));
            assertTrue(LibrarySearch.personal(library, "并发", CONTENT,
                    SearchFilter.ALL, "", "笔记", () -> false).isEmpty());
            assertEquals(2, LibrarySearch.personal(library, "报告", NAME, SearchFilter.ALL, "").size());
            assertEquals(1, LibrarySearch.personal(library, "报告", ALL, SearchFilter.ALL, "归档").size());
            assertTrue(LibrarySearch.personal(library, "仅授权", CONTENT, SearchFilter.ALL, "").isEmpty());
            assertTrue(LibrarySearch.personal(library, "并发", CONTENT, SearchFilter.ALL, "归档").isEmpty());
            assertTrue(new SearchService(library.repository(), Set.of()).byName("").isEmpty());
            assertTrue(new SearchService(library.repository(), Set.of(b)).byContent("并发").isEmpty());
            library.pause(a, true);
            assertTrue(LibrarySearch.personal(library, "并发", ALL, SearchFilter.ALL, "").isEmpty());
            assertEquals(2, LibrarySearch.personal(library, "", ALL, SearchFilter.ALL, "").size());
            library.remove(b);
            assertTrue(LibrarySearch.personal(library, "", ALL, SearchFilter.ALL, "").isEmpty());
        }
    }

    @Test
    void disconnectedSourceNeverLeaksCachedNamesAndDemoRemainsSeparate() throws Exception {
        var root = Files.createDirectory(temp.resolve("个人"));
        var file = Files.writeString(root.resolve("个人记录.txt"), "我的内容");
        try (var library = new LocalLibrary(temp.resolve("data/index.db")); var demo = DemoLibrary.open()) {
            long id = library.add("我的文件", new ScanSource(root));
            library.refresh(id, progress -> {});
            assertTrue(LibrarySearch.personal(library, "实验报告", NAME, SearchFilter.ALL, "").isEmpty());
            assertTrue(demo.search("个人记录", NAME, SearchFilter.ALL, "").isEmpty());
            assertEquals(1, LibrarySearch.personal(library, "", ALL, SearchFilter.ALL, "").size());
            Files.delete(file);
            Files.delete(root);
            assertEquals(1, library.repository().files(id).size());
            assertTrue(LibrarySearch.personal(library, "", ALL, SearchFilter.ALL, "").isEmpty());
        }
    }
}
