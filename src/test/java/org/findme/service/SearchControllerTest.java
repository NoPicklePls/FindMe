package org.findme.service;

import org.findme.access.ScanSource;
import org.findme.ai.CloudAssistant;
import org.findme.search.SearchFilter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.findme.service.LibrarySearch.Scope.CONTENT;
import static org.junit.jupiter.api.Assertions.*;

/** 在测试线程手动接收后台回调，不启动 JavaFX，也不访问个人文件库。 */
class SearchControllerTest {
    @TempDir Path temp;
    private final LinkedBlockingQueue<Runnable> events = new LinkedBlockingQueue<>();

    private Runnable next() throws InterruptedException {
        var event = events.poll(15, TimeUnit.SECONDS);
        assertNotNull(event, "等待后台回调超时");
        return event;
    }

    @Test void delayedResultsCannotOverwriteANewerQuery() throws Exception {
        try (var worker = Executors.newSingleThreadExecutor();
             var sources = new SourceController(temp.resolve("db/index.db"), events::add);
             var search = new SearchController(sources, worker, events::add, new CloudAssistant(), plan -> {})) {
            search.search(true, "线程池", CONTENT, SearchFilter.ALL, "", Set.of(),
                    (rows, notice) -> fail("旧查询不应更新界面"), error -> fail(error));
            var late = next();
            var shown = new ArrayList<LibrarySearch.Result>();
            search.search(true, "线程池 复用", CONTENT, SearchFilter.ALL, "课程资料", Set.of(),
                    (rows, notice) -> { assertTrue(notice.isEmpty()); shown.addAll(rows); }, error -> fail(error));
            next().run();
            late.run();
            assertEquals(1, shown.size());
            assertEquals("课程资料/定稿", shown.getFirst().folder());
        }
    }

    @Test void editingFiltersDiscardsCloudReplyAndKeepsLocalPlan() throws Exception {
        var cloud = new CloudAssistant();
        cloud.enable((task, input) -> """
                {"action":"SEARCH","fileName":"报告","content":"","extension":"","modifiedWithinDays":0}
                """, false);
        var plans = new ArrayList<CloudAssistant.SearchProposal>();
        try (var session = new SmartSession(cloud, events::add, plans::add)) {
            session.submit("找报告");
            session.submit("找报告");
            var late = next();
            session.filterEdited();
            late.run();
            assertEquals(1, plans.size());
            assertSame(plans.getFirst(), session.plan());
            session.submit("找报告");
            next().run();
            assertEquals(3, plans.size());
            assertEquals("报告", session.plan().fileName());
        }
    }

    @Test void scanAndPauseRespectMetadataOnlyAccess() throws Exception {
        var root = Files.createDirectory(temp.resolve("资料"));
        Files.writeString(root.resolve("报告.txt"), "仅授权文件名时不能预览");
        try (var sources = new SourceController(temp.resolve("db/index.db"), events::add)) {
            sources.save(null, "资料", new ScanSource(root), () -> {}, error -> fail(error));
            while (sources.sources().isEmpty() || sources.busyCount() > 0 || sources.sources().getFirst().count() == 0) {
                next().run();
            }
            var source = sources.sources().getFirst();
            var repo = sources.library().repository();
            var library = WorkspaceSelection.load(repo, Set.of(source.id()));
            assertEquals(1, library.files().size());
            var file = library.files().getFirst();
            assertEquals("文件名匹配", WorkspaceData.preview(repo, file, "文件名匹配"));
            sources.pause(source, () -> {}, error -> fail(error));
            while (!sources.sources().getFirst().paused()) next().run();
            assertTrue(WorkspaceSelection.load(repo, Set.of()).files().isEmpty());
            assertEquals("暂无可预览的授权正文", WorkspaceData.preview(repo, file, ""));
        }
    }
}
