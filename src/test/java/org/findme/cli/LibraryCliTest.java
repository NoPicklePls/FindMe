package org.findme.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.ScanService;
import org.findme.search.SearchService;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LibraryCliTest {
    @TempDir Path temp;

    @Test
    void validatesInputWithoutCreatingLibrary() {
        Path db = temp.resolve("index.db");
        assertEquals(2, LibraryCli.run(db, "search", " ").code());
        assertEquals(2, LibraryCli.run(db, "search", "文".repeat(257)).code());
        assertEquals(2, LibraryCli.run(db, "workspace", "abc").code());
        assertEquals(2, LibraryCli.run(db, "detail", "x.txt").code());
        assertEquals(1, LibraryCli.run(db, "workspaces").code());
        assertFalse(Files.exists(db));
    }

    @Test
    void queriesSharedLibraryAndHonorsPause() throws Exception {
        Path db = temp.resolve("data/index.db");
        var repo = new ScanRepository(db);
        var folder = Files.createDirectory(temp.resolve("我的资料"));
        Path file = Files.writeString(folder.resolve("实验 报告.txt"), "线程池");
        var source = new ScanSource(folder, AccessLevel.CONTENT, Map.of(), Set.of(), true);
        long id = repo.saveProfile(0, "课程", source, false);
        var store = new WorkspaceStore(repo);
        long space = store.create("复习").id();
        try (var scanner = new ScanService(repo)) {
            scanner.refresh(id).get();
            new SearchService(repo).rebuild(id);
            assertTrue(store.add(space, scanner.files(id).getFirst()));
        }
        assertEquals("name", data(db, "search", "实验").get(0).get("match").asText());
        assertEquals("content", data(db, "search", "线程池").get(0).get("match").asText());
        assertEquals(file.toString(), data(db, "detail", file.toString()).get("path").asText());
        assertEquals(1, LibraryCli.run(db, "detail", db.toString()).code());
        assertEquals("复习", data(db, "workspaces").get(0).get("name").asText());
        assertEquals(1, data(db, "workspace", "" + space).size());
        repo.saveProfile(id, "课程", source, true);
        assertTrue(data(db, "search", "实验").isEmpty());
        assertTrue(data(db, "workspace", "" + space).isEmpty());
        assertEquals(1, LibraryCli.run(db, "detail", file.toString()).code());
    }

    private static com.fasterxml.jackson.databind.JsonNode data(Path db, String... args) throws Exception {
        var result = LibraryCli.run(db, args);
        assertEquals(0, result.code(), result.json());
        return new ObjectMapper().readTree(result.json()).get("data");
    }
}
