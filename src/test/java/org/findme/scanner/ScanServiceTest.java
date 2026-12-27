package org.findme.scanner;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.ScanResult;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(25)
class ScanServiceTest {
    @TempDir
    Path tempDir;
    private Path database;
    private ScanRepository repository;
    private ScanSource source;

    @BeforeEach
    void setUp() throws Exception {
        database = tempDir.resolve("index.db");
        repository = new ScanRepository(database);
        source = new ScanSource(Files.createDirectory(tempDir.resolve("课程")));
    }

    @Test
    void refreshPersistsOnlyAllowedFilesAcrossRestarts() throws Exception {
        Path kept = Files.createFile(source.root().resolve("作业.txt"));
        Files.createFile(Files.createDirectory(source.root().resolve("target")).resolve("构建文件"));
        long id;
        try (var service = new ScanService(repository)) {
            id = service.saveSource(source);
            var summary = service.refresh(id).get(10, SECONDS);
            assertEquals(1, summary.indexed());
            assertEquals(1, summary.skipped());
            assertTrue(summary.failures().isEmpty());
        }

        try (var reopened = new ScanService(new ScanRepository(database))) {
            assertEquals(1, reopened.files(id).size());
            assertEquals(kept, reopened.files(id).getFirst().path());
        }
    }

    @Test
    void partialScanKeepsOnlyUnconfirmedWorkspaceLinksUntilRecovery() throws Exception {
        Path folder = Files.createDirectories(source.root().resolve("课程资料/初稿"));
        Path report = Files.createFile(folder.resolve("报告"));
        Path removed = Files.createFile(source.root().resolve("已删除"));
        var workspaces = new WorkspaceStore(repository);
        long space = workspaces.create("课程").id();
        long id = repository.saveSource(source);
        try (var service = new ScanService(repository)) {
            service.refresh(id).get(10, SECONDS);
            for (var file : service.files(id)) assertTrue(workspaces.add(space, file));
        }
        Files.delete(removed);
        var failure = new ScanResult.Failure(folder.getParent(), "模拟子目录访问失败");
        try (var partial = new ScanService(repository,
                ignored -> new ScanResult(List.of(), List.of(), List.of(failure)))) {
            assertEquals(List.of(failure), partial.refresh(id).get(10, SECONDS).failures());
            assertTrue(workspaces.files(space).isEmpty());
        }
        Files.createFile(removed);
        try (var service = new ScanService(repository)) {
            service.refresh(id).get(10, SECONDS);
            assertEquals(1, workspaces.files(space).size());
            assertEquals(report, workspaces.files(space).getFirst().path());
        }
    }

    @Test
    void missingRootReportsFailureAndKeepsLastSnapshot() throws Exception {
        Path file = Files.createFile(source.root().resolve("已保存.txt"));
        try (var service = new ScanService(repository)) {
            long id = service.saveSource(source);
            service.refresh(id).get(10, SECONDS);
            var previous = service.files(id);
            assertEquals(1, previous.size());
            Files.delete(file);
            Files.delete(source.root());

            var task = service.refresh(id);
            var error = assertThrows(ExecutionException.class, () -> task.get(10, SECONDS));
            assertInstanceOf(NoSuchFileException.class, error.getCause());
            assertEquals(previous, service.files(id));
        }
    }

    @Test
    void rejectsDisabledAndUnknownSourcesBeforeScheduling() throws Exception {
        var disabled = new ScanSource(source.root(), AccessLevel.NONE, Map.of(), Set.of(), true);
        try (var service = new ScanService(repository)) {
            long id = service.saveSource(disabled);
            assertThrows(IllegalArgumentException.class, () -> service.refresh(id));
            assertThrows(IllegalArgumentException.class, () -> service.refresh(-1));
        }
    }

    @Test
    void disablingAndReenablingRequiresRescanAndKeepsOtherSources() throws Exception {
        Path ownFile = Files.createFile(source.root().resolve("原件.txt"));
        var other = new ScanSource(Files.createDirectory(tempDir.resolve("其他")));
        Files.createFile(other.root().resolve("保留.txt"));
        try (var service = new ScanService(repository)) {
            long first = service.saveSource(source);
            long second = service.saveSource(other);
            service.refresh(first).get(10, SECONDS);
            service.refresh(second).get(10, SECONDS);

            long disabled = service.saveSource(new ScanSource(source.root(), AccessLevel.NONE,
                    Map.of(), Set.of(), true));
            assertTrue(service.files(first).isEmpty());
            assertTrue(service.files(disabled).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> service.refresh(disabled));
            long enabled = service.saveSource(source);
            assertTrue(service.files(enabled).isEmpty());
            service.refresh(enabled).get(10, SECONDS);
            assertEquals(1, service.files(enabled).size());
            assertTrue(service.revoke(enabled));
            assertTrue(service.files(enabled).isEmpty());
            assertEquals(1, service.files(second).size());
            assertTrue(Files.exists(ownFile));
        }
    }

    @Test
    void differentSourcesRunTogetherAndRepeatedRequestsShareOneTask() throws Exception {
        var bothStarted = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var other = new ScanSource(Files.createDirectory(tempDir.resolve("实验")));
        Files.createFile(source.root().resolve("甲.txt"));
        Files.createFile(other.root().resolve("乙.txt"));
        try (var service = new ScanService(repository, item -> {
            bothStarted.countDown();
            awaitRelease(release);
            return DirectoryScanner.scan(item);
        })) {
            long a = service.saveSource(source);
            long b = service.saveSource(other);
            var first = service.refresh(a);
            var second = service.refresh(b);
            try {
                assertTrue(bothStarted.await(10, SECONDS));
                assertSame(first, service.refresh(a));
            } finally {
                release.countDown();
            }
            assertEquals(1, first.get(10, SECONDS).indexed());
            assertEquals(1, second.get(10, SECONDS).indexed());
            assertEquals("甲.txt", service.files(a).getFirst().fileName());
            assertEquals("乙.txt", service.files(b).getFirst().fileName());
        }
    }

    @Test
    void cancelledScanCannotOverwriteANewerScanOfTheSameSource() throws Exception {
        Path old = Files.createFile(source.root().resolve("旧文件"));
        var captured = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        long id;
        try (var service = new ScanService(repository, item -> {
            var result = DirectoryScanner.scan(item);
            if (result.files().getFirst().path().equals(old)) {
                captured.countDown();
                awaitRelease(release);
            }
            return result;
        })) {
            id = service.saveSource(source);
            var first = service.refresh(id);
            try {
                assertTrue(captured.await(10, SECONDS));
                assertTrue(first.cancel(false));
                Files.delete(old);
                Files.createFile(source.root().resolve("新文件"));
                service.refresh(id).get(10, SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertEquals("新文件", repository.files(id).getFirst().fileName());
    }

    @Test
    void revokeAndRegrantCannotResurrectLateResults() throws Exception {
        Files.createFile(source.root().resolve("旧记录.txt"));
        var captured = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        long newId;
        try (var service = new ScanService(repository, item -> {
            var snapshot = DirectoryScanner.scan(item);
            captured.countDown();
            awaitRelease(release);
            return snapshot;
        })) {
            long oldId = service.saveSource(source);
            assertTrue(repository.replaceFiles(oldId, DirectoryScanner.scan(source).files()));
            assertEquals(1, service.files(oldId).size());
            var oldTask = service.refresh(oldId);
            try {
                assertTrue(captured.await(10, SECONDS));
                assertTrue(service.revoke(oldId));
                assertTrue(oldTask.isCancelled());
                assertTrue(service.files(oldId).isEmpty());
                assertThrows(IllegalArgumentException.class, () -> service.refresh(oldId));
                newId = service.saveSource(source);
                assertNotEquals(oldId, newId);
            } finally {
                release.countDown();
            }
        }

        assertTrue(repository.files(newId).isEmpty());
        // 同时检查数据库中的实际行数，确保撤销后旧记录已被删除。
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM indexed_files")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
        }
    }

    private static void awaitRelease(CountDownLatch release) throws IOException {
        while (true) {
            try {
                if (release.await(10, SECONDS)) {
                    return;
                }
                throw new IOException("测试超时，任务未被释放");
            } catch (InterruptedException ignored) {
                // 仅用于测试。模拟已完成读取、无法及时响应取消的任务，强制结果晚于重新授权。
            }
        }
    }
}
