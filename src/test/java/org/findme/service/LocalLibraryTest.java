package org.findme.service;

import org.findme.access.ScanSource;
import org.findme.search.SearchService;
import org.findme.storage.WorkspaceStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.findme.access.AccessLevel.CONTENT;
import static org.findme.access.AccessLevel.METADATA;
import static org.findme.access.AccessLevel.NONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalLibraryTest {
    @TempDir Path temp;
    private Path db;
    private Path root;
    private ScanSource content;

    @BeforeEach
    void prepare() throws IOException {
        db = temp.resolve("数据/索引.db");
        root = Files.createDirectories(temp.resolve("文档/课程资料"));
        content = new ScanSource(root, CONTENT, Map.of(), Set.of(), true);
    }

    @Test
    void keepsNameRulesAndSearchableFilesAcrossRestartsAndRefreshesChanges() throws Exception {
        var folder = Files.createDirectory(root.resolve("定稿"));
        var report = Files.writeString(folder.resolve("报告.txt"), "线程池");
        Files.writeString(root.resolve("报告.txt"), "禁止读取");
        Files.createFile(folder.resolve("排除.txt"));
        Files.createFile(Files.createDirectory(root.resolve("target")).resolve("生成物"));
        var rules = new ScanSource(root, METADATA, Map.of(Path.of("定稿"), CONTENT),
                Set.of(Path.of("定稿/排除.txt")), true);
        LocalLibrary.Source first;
        try (var library = new LocalLibrary(db)) {
            long id = library.add("  作业  ", rules);
            assertNull(library.sources().getFirst().updated());
            var messages = new ArrayList<String>();
            var result = library.refresh(id, messages::add);
            assertEquals(2, result.count());
            assertEquals(2, result.skipped());
            assertEquals(2, messages.size());
            assertTrue(result.failures().isEmpty());
            first = library.sources().getFirst();
            assertEquals("作业", first.name());
            assertNotNull(first.updated());
            assertEquals(id, library.edit(id, "课程", rules));
        }
        try (var library = new LocalLibrary(db)) {
            assertEquals(new LocalLibrary.Source(first.id(), "课程", rules, false, true, 2, first.updated()),
                    library.sources().getFirst());
            var search = new SearchService(library.repository());
            assertEquals(2, search.byName("报告").size());
            assertEquals(1, search.byContent("线程池").size());
            assertTrue(search.byContent("禁止读取").isEmpty());
            Files.delete(report);
            Files.writeString(folder.resolve("笔记.txt"), "新内容");
            library.refresh(first.id(), text -> {});
            assertEquals(1, search.byName("报告").size());
            assertTrue(search.byContent("线程池").isEmpty());
            assertEquals(1, search.byContent("新内容").size());
        }
    }

    @Test
    void pauseAndRevokeInvalidateTheOldIdAndLeaveOtherFilesIntact() throws Exception {
        var note = Files.writeString(root.resolve("复习.txt"), "高数笔记");
        var other = Files.createDirectory(temp.resolve("另一门课"));
        Files.writeString(other.resolve("复习.txt"), "其他笔记");
        long paused;
        try (var library = new LocalLibrary(db)) {
            long first = library.add("高数", content);
            long second = library.add("英语", new ScanSource(other));
            library.refresh(first, text -> {});
            library.refresh(second, text -> {});
            var search = new SearchService(library.repository());
            assertEquals(2, search.byName("复习").size());
            paused = library.pause(first, true);
            assertNotEquals(first, paused);
            assertTrue(search.byContent("高数").isEmpty());
            assertEquals(1, search.byName("复习").size());
            assertFalse(library.repository().replaceFiles(first, List.of()));
        }
        try (var library = new LocalLibrary(db)) {
            var pausedSource = library.sources().stream().filter(s -> s.id() == paused).findFirst().orElseThrow();
            assertTrue(pausedSource.paused());
            assertFalse(pausedSource.online());
            assertEquals(content, pausedSource.config());
            assertThrows(IllegalArgumentException.class, () -> library.refresh(paused, text -> {}));
            long active = library.pause(paused, false);
            library.refresh(active, text -> {});
            var search = new SearchService(library.repository());
            assertEquals(1, search.byContent("高数").size());
            library.remove(active);
            assertEquals(1, library.sources().size());
            assertTrue(search.byContent("高数").isEmpty());
            assertEquals(1, search.byName("复习").size());
            assertEquals("高数笔记", Files.readString(note));
        }
    }

    @Test
    void failedWorkspacePathsSurviveUnrelatedNoticesUntilIndividuallyRechecked() throws Exception {
        var folder = Files.createDirectory(root.resolve("临时不可访问"));
        var kept = Files.createFile(folder.resolve("保留"));
        var removed = Files.createFile(folder.resolve("移除"));
        try (var library = new LocalLibrary(db)) {
            long id = library.add("资料", new ScanSource(root));
            library.refresh(id, text -> {});
            var workspaces = new WorkspaceStore(library.repository());
            long space = workspaces.create("课程").id();
            for (var file : library.repository().files(id)) assertTrue(workspaces.add(space, file));

            // 暂时把上级目录换成普通文件。局部核对会发现上级无法遍历，避免依赖系统权限。
            var backup = Files.move(folder, temp.resolve("暂存"));
            Files.createFile(folder);
            var failed = library.update(id, Set.of(kept, removed), false, text -> {});
            assertEquals(2, failed.failures().size());
            assertTrue(workspaces.files(space).isEmpty());
            var unrelated = Files.createFile(root.resolve("其他资料"));
            library.update(id, Set.of(unrelated), false, text -> {});
            assertTrue(workspaces.files(space).isEmpty());

            Files.delete(folder);
            Files.move(backup, folder);
            Files.delete(removed);
            // 失败时已移除了索引记录。这次核对确认文件消失，变更列表为空也应解除关联。
            var checked = library.update(id, Set.of(removed), false, text -> {});
            assertEquals(0, checked.removed());
            assertEquals(1, checked.failures().size());
            Files.createFile(removed);
            library.refresh(id, text -> {});
            assertEquals(1, workspaces.files(space).size());
            assertEquals(kept, workspaces.files(space).getFirst().path());
        }
    }

    @Test
    void reportsProgressInBatchesAndKeepsTheFinalRemainder() throws Exception {
        for (int i = 0; i < 403; i++) Files.createFile(root.resolve("样例" + i));
        try (var library = new LocalLibrary(db)) {
            long id = library.add("文件", new ScanSource(root));
            var messages = new ArrayList<String>();
            var result = library.refresh(id, messages::add);
            assertEquals(List.of("正在扫描文件", "已扫描 200 个文件", "已扫描 400 个文件"), messages);
            assertEquals(403, result.count());
        }
    }

    @Test
    void revokeBetweenScanningAndIndexingCancelsTheOldJob() throws Exception {
        var note = Files.writeString(root.resolve("报告.txt"), "样例内容");
        try (var library = new LocalLibrary(db)) {
            long id = library.add("课程", content);
            var messages = new ArrayList<String>();
            assertThrows(CancellationException.class, () -> library.refresh(id, message -> {
                messages.add(message);
                if (messages.size() == 2) {
                    // 新的文件列表已准备好，正文尚未打开。此时模拟撤销，并立刻重新授权为仅属性。
                    try {
                        library.remove(id);
                        library.add("课程", new ScanSource(root));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
            }));
            var current = library.sources().getFirst();
            assertNotEquals(id, current.id());
            assertNull(current.updated());
            assertEquals(0, current.count());
            assertTrue(new SearchService(library.repository()).byContent("样例").isEmpty());
            assertTrue(Files.exists(note));
        }
    }

    @Test
    void downgradingToMetadataInvalidatesOldContentAndSkipsIndexCreation() throws Exception {
        Files.writeString(root.resolve("笔记.txt"), "课程内容");
        try (var library = new LocalLibrary(db)) {
            long id = library.add("课程", content);
            library.refresh(id, text -> {});
            Path index = library.repository().snapshot(id).orElseThrow().directory();
            assertTrue(Files.isDirectory(index));
            long basic = library.edit(id, "课程", new ScanSource(root));
            assertNotEquals(id, basic);
            assertTrue(Files.notExists(index));
            assertTrue(library.repository().files(id).isEmpty());
            assertNull(library.sources().getFirst().updated());
            Files.writeString(root.resolve("损坏.docx"), "无法解析");
            assertTrue(library.refresh(basic, text -> {}).failures().isEmpty());
            assertEquals(2, library.sources().getFirst().count());
            assertTrue(Files.notExists(library.repository().snapshot(basic).orElseThrow().directory()));
            assertTrue(new SearchService(library.repository()).byContent("课程内容").isEmpty());
        }
    }

    @Test
    void rejectsInvalidNamesOverlapsStorageAndReassignmentWithoutChangingPermissions() throws Exception {
        var child = Files.createDirectory(root.resolve("子目录"));
        var other = Files.createDirectory(temp.resolve("其他"));
        try (var library = new LocalLibrary(db)) {
            long id = library.add("Java", new ScanSource(root));
            assertThrows(IllegalArgumentException.class, () -> library.add("重复", content));
            assertThrows(IllegalArgumentException.class, () -> library.add("java", new ScanSource(other)));
            assertThrows(IllegalArgumentException.class, () -> library.add("　", new ScanSource(other)));
            assertThrows(IllegalArgumentException.class, () -> library.add("a/b", new ScanSource(other)));
            assertThrows(IllegalArgumentException.class, () -> library.add(" 全部位置 ", new ScanSource(other)));
            assertThrows(IllegalArgumentException.class, () -> library.add("其他",
                    new ScanSource(other, NONE, Map.of(), Set.of(), true)));
            assertThrows(IllegalArgumentException.class, () -> library.edit(id, "Java", new ScanSource(other)));
            assertThrows(IOException.class, () -> library.add("丢失", new ScanSource(temp.resolve("不存在"))));
            for (Path path : Set.of(child, root.getParent(), db.getParent(), temp,
                    Files.createDirectory(db.getParent().resolve("索引")))) {
                assertThrows(IllegalArgumentException.class, () -> library.add("冲突", new ScanSource(path)));
            }
            assertEquals(1, library.sources().size());
            assertEquals(METADATA, library.sources().getFirst().config().level());
        }
    }

    @Test
    void offlineRootKeepsCachedRecordsAndCanStillBeRevoked() throws Exception {
        Path note = Files.writeString(root.resolve("作业.txt"), "内容");
        try (var library = new LocalLibrary(db)) {
            long id = library.add("作业", content);
            library.refresh(id, text -> {});
            Files.delete(note);
            Files.delete(root);
            assertFalse(library.sources().getFirst().online());
            assertThrows(IOException.class, () -> library.refresh(id, text -> {}));
            assertEquals(1, library.sources().getFirst().count());
            assertNull(library.sources().getFirst().updated());
            long basic = library.edit(id, "作业", new ScanSource(root));
            assertEquals(0, library.sources().getFirst().count());
            library.remove(basic);
            assertTrue(library.sources().isEmpty());
        }
    }

    @Test
    void partialIndexReportsFailuresButStillAllowsNameAndOtherBodySearch() throws Exception {
        Files.writeString(root.resolve("报告.txt"), "有效正文");
        Path damaged = Files.writeString(root.resolve("损坏.docx"), "损坏文件");
        try (var library = new LocalLibrary(db)) {
            long id = library.add("部分损坏", content);
            var result = library.refresh(id, text -> {});
            assertEquals(1, result.failures().size());
            assertEquals(damaged, result.failures().getFirst().path());
            assertFalse(result.failures().getFirst().reason().isBlank());
        }
        try (var library = new LocalLibrary(db)) {
            assertNull(library.sources().getFirst().updated());
            var search = new SearchService(library.repository());
            assertEquals(1, search.byName("损坏").size());
            assertEquals(1, search.byContent("有效正文").size());
        }
    }
}
