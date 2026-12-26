package org.findme.scanner;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class SourceWatcherTest {
    @TempDir Path temp;
    private record Batch(long id, Set<Path> paths) {}
    private final LinkedBlockingQueue<Batch> changes = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Long> warnings = new LinkedBlockingQueue<>();
    private SourceWatcher watcher;

    @BeforeEach
    void start() throws IOException {
        watcher = new SourceWatcher((id, paths) -> changes.add(new Batch(id, paths)),
                (id, message) -> warnings.add(id));
    }

    @AfterEach
    void shutdown() {
        watcher.close();
    }

    private Set<Path> next(long id) throws InterruptedException {
        Batch change = changes.poll(5, TimeUnit.SECONDS);
        assertNotNull(change, "没有收到变化通知");
        assertEquals(id, change.id());
        return change.paths();
    }

    @Test
    void mergesRapidWritesAndReportsBothSidesOfRename() throws Exception {
        Path nested = Files.createDirectories(temp.resolve("课设/文档/定稿"));
        Path file = nested.resolve("报告.txt");
        watcher.watch(1, new ScanSource(temp));
        Files.writeString(file, "初稿");
        Files.writeString(file, "定稿");
        assertEquals(Set.of(file), next(1));
        Files.writeString(file, "更新");
        assertEquals(Set.of(file), next(1));
        Path renamed = Files.move(file, nested.resolve("笔记.txt"));
        assertEquals(Set.of(file, renamed), next(1));
        Files.delete(renamed);
        assertEquals(Set.of(renamed), next(1));
        assertTrue(warnings.isEmpty());
    }

    @Test
    void watchesNewSubtreeAfterMovingItIntoSourceAndRenaming() throws Exception {
        Path root = Files.createDirectory(temp.resolve("来源"));
        Path other = Files.createDirectory(temp.resolve("其他"));
        Files.createDirectories(other.resolve("甲/乙"));
        watcher.watch(1, new ScanSource(root));
        Path moved = Files.move(other, root.resolve("移入"));
        assertTrue(next(1).contains(moved));
        Path first = Files.createFile(moved.resolve("甲/乙/添加.txt"));
        assertEquals(Set.of(first), next(1));
        Path renamed = Files.move(moved, root.resolve("重命名"));
        assertTrue(next(1).containsAll(Set.of(moved, renamed)));
        Path second = Files.createFile(renamed.resolve("甲/乙/另一个.txt"));
        assertEquals(Set.of(second), next(1));
    }

    @Test
    void ignoresExcludedItemsAndDefaultFoldersButAllowsAFileNamedTarget() throws Exception {
        Path hidden = Files.createDirectories(temp.resolve("隐私/笔记"));
        Path ignored = Files.createDirectory(temp.resolve("target"));
        Path allowed = Files.createDirectory(temp.resolve("课程"));
        watcher.watch(7, new ScanSource(temp, AccessLevel.METADATA, Map.of(),
                Set.of(Path.of("隐私"), Path.of("保密.txt")), true));
        Files.createFile(hidden.resolve("日记.txt"));
        Files.createFile(ignored.resolve("cache"));
        Files.createFile(temp.resolve("保密.txt"));
        Files.createFile(Files.createDirectory(temp.resolve(".git")).resolve("HEAD"));
        Path file = Files.createFile(allowed.resolve("target"));
        assertEquals(Set.of(file), next(7));
        assertTrue(warnings.isEmpty());
    }

    @Test
    void stopDropsQueuedEventsWithoutAffectingAnotherSource() throws Exception {
        Path first = Files.createDirectory(temp.resolve("一"));
        Path second = Files.createDirectory(temp.resolve("二"));
        watcher.watch(1, new ScanSource(first));
        watcher.watch(2, new ScanSource(second));
        Files.createFile(first.resolve("暂停前.txt"));
        watcher.stop(1);
        watcher.stop(1);
        Files.createFile(first.resolve("暂停后.txt"));
        Path file = Files.createFile(second.resolve("文件.txt"));
        assertEquals(Set.of(file), next(2));
        watcher.close();
        watcher.close();
        Files.delete(file);
        assertNull(changes.poll(500, TimeUnit.MILLISECONDS));
        assertThrows(IOException.class, () -> watcher.watch(3, new ScanSource(first)));
    }

    @Test
    void lostRootRequestsRecheckAndCanBeRegisteredAgain() throws Exception {
        Path root = Files.createDirectory(temp.resolve("可移除来源"));
        watcher.watch(3, new ScanSource(root));
        Files.delete(root);
        assertEquals(3L, warnings.poll(5, TimeUnit.SECONDS));
        assertEquals(Set.of(root), next(3));
        Files.createDirectory(root);
        watcher.watch(3, new ScanSource(root));
        Path file = Files.createFile(root.resolve("已恢复.txt"));
        assertEquals(Set.of(file), next(3));
    }

    @Test
    void keepsTheLatestSpellingOfAReplacedFile() throws Exception {
        Path old = Files.createFile(temp.resolve("Note.TXT"));
        watcher.watch(4, new ScanSource(temp));
        Files.delete(old);
        Path last = Files.createFile(temp.resolve("note.txt"));
        var paths = next(4);
        assertTrue(paths.stream().anyMatch(path -> path.toString().equals(last.toString())));
    }

    @Test
    void repeatedWatchReplacesRulesAndRejectsDisabledOrMissingRoots() throws Exception {
        Path hidden = Files.createDirectory(temp.resolve("笔记"));
        watcher.watch(1, new ScanSource(temp));
        watcher.watch(1, new ScanSource(temp, AccessLevel.METADATA, Map.of(), Set.of(Path.of("笔记")), true));
        Files.createFile(hidden.resolve("已排除.txt"));
        Path visible = Files.createFile(temp.resolve("公开.txt"));
        assertEquals(Set.of(visible), next(1));
        var disabled = new ScanSource(temp, AccessLevel.NONE, Map.of(), Set.of(), true);
        assertThrows(AccessDeniedException.class, () -> watcher.watch(1, disabled));
        assertThrows(IOException.class, () -> watcher.watch(2, new ScanSource(temp.resolve("不存在"))));
        Files.delete(visible);
        assertNull(changes.poll(500, TimeUnit.MILLISECONDS));
    }
}
