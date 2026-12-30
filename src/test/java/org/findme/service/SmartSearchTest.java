package org.findme.service;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.ai.CloudAssistant;
import org.findme.search.SearchFilter;
import org.findme.storage.WorkspaceCatalog;
import org.findme.storage.WorkspaceStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SmartSearchTest {
    @TempDir Path temp;

    @Test void cloudExpandsOnlyWithinBoundedSchema() throws Exception {
        var ai = new CloudAssistant();
        String reply = """
                {"action":"SEARCH","fileName":"","content":"","extension":"","modifiedWithinDays":0,
                 "topic":"计算机网络","related":["计网","TCP","TCP"],"purpose":"实验报告","purposeTerms":["实验"]}
                """;
        ai.enable((task, json) -> reply, false);
        var proposal = ai.suggestSearch("帮我找我的计算机网络实验报告").orElseThrow();
        assertEquals(List.of("计网", "TCP"), proposal.related());
        assertEquals("", proposal.fileName());
        assertEquals("", proposal.content());
        ai.enable((task, json) -> reply.replace("related", "execute"), false);
        assertThrows(IOException.class, () -> ai.suggestSearch("查询"));
        ai.enable((task, json) -> reply.replace("计网", "x".repeat(25)), false);
        assertThrows(IOException.class, () -> ai.suggestSearch("查询"));
    }

    @Test void ranksAndExplainsWithoutRequiringLiteralCourseName() throws Exception {
        var root = Files.createDirectory(temp.resolve("资料"));
        var course = Files.createDirectory(root.resolve("计网"));
        Files.writeString(course.resolve("实验二.txt"), "Wireshark 抓包，分析 TCP 报文");
        Files.writeString(course.resolve("01.txt"), "练习");
        Files.writeString(root.resolve("实验记录.txt"), "VLAN 配置");
        Files.writeString(root.resolve("Java实验报告.txt"), "多线程");
        Files.writeString(root.resolve("笔记.txt"), "无关");
        Files.writeString(Files.createDirectory(root.resolve("私密")).resolve("草稿.txt"), "TCP");
        try (var lib = new LocalLibrary(Files.createDirectory(temp.resolve("data")).resolve("library.db"))) {
            long id = lib.add("课程", new ScanSource(root, AccessLevel.CONTENT,
                    Map.of(Path.of("私密"), AccessLevel.METADATA), Set.of(), true));
            lib.refresh(id, t -> {});
            var repo = lib.repository();
            var store = new WorkspaceStore(repo);
            var ws = store.create("备考").id();
            store.add(ws, repo.files(id).stream().filter(f -> f.fileName().equals("笔记.txt")).findFirst().orElseThrow());
            var catalog = new WorkspaceCatalog(repo);
            var category = catalog.createCategory(ws, 0, "专题");
            catalog.edit(catalog.view(ws).items().getFirst(), category, Set.of(catalog.createTag(0, "计网")));
            var plan = SmartSearch.local("帮我找我的计算机网络实验报告");
            var results = SmartSearch.find(repo, null, Set.of(id), "", SearchFilter.ALL, plan, () -> false);
            assertEquals(5, results.size());
            assertEquals("实验二.txt", results.getFirst().file().fileName());
            assertEquals(1, results.getFirst().hits().size());
            assertTrue(results.stream().anyMatch(r -> r.reason().contains("标签")));
            assertTrue(results.stream().anyMatch(r -> r.reason().contains("目录含")));
            assertEquals("Java实验报告.txt", results.getLast().file().fileName());
            assertTrue(SmartSearch.find(repo, null, Set.of(), "", SearchFilter.ALL, plan, () -> false).isEmpty());
            for (String term : List.of("备考", "专题")) {
                var rows = SmartSearch.find(repo, null, Set.of(id), "", SearchFilter.ALL, SmartSearch.local(term), () -> false);
                assertEquals(List.of("笔记.txt"), rows.stream().map(r -> r.file().fileName()).toList());
            }
            var exact = new SearchProposal("实验", "TCP", "txt", 14);
            assertEquals(1, SmartSearch.find(repo, null, Set.of(id), "", SearchFilter.recent("txt", 14, 0, Long.MAX_VALUE), exact, () -> false).size());
            assertTrue(SmartSearch.find(repo, null, Set.of(id), "", SearchFilter.recent("pdf", 14, 0, Long.MAX_VALUE), plan, () -> false).isEmpty());
        }
    }

    @Test void localSuggestionsKeepExplicitTypeAndDate() {
        assertEquals("Java Web", SmartSearch.local("帮我找Java Web实验报告").topic());
        var proposal = SmartSearch.local("帮我找最近两周的数据库实验报告 PDF");
        assertEquals(14, proposal.modifiedWithinDays());
        assertEquals("pdf", proposal.extension());
        assertEquals("数据库", proposal.topic());
        assertTrue(proposal.related().contains("SQL"));
    }
}
