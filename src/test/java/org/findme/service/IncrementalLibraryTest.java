package org.findme.service;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.search.SearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class IncrementalLibraryTest {
    @TempDir Path temp;
    private Path root;
    private Path db;
    private ScanSource config;

    @BeforeEach
    void prepare() throws IOException {
        root = Files.createDirectory(temp.resolve("资料"));
        db = temp.resolve("数据库/index.db");
        config = new ScanSource(root, AccessLevel.CONTENT, Map.of(), Set.of(Path.of("排除")), true);
    }

    @Test
    void startupReusesUnchangedVersionAndParsesOnlyNewOrEditedFiles() throws Exception {
        Path keep = Files.writeString(root.resolve("保留.txt"), "原始段落");
        Path edit = Files.writeString(root.resolve("编辑.txt"), "早期文字");
        Path remove = Files.writeString(root.resolve("删除.txt"), "废弃段落");
        long id;
        String version;
        try (var library = new LocalLibrary(db)) {
            id = library.add("课堂", config);
            assertEquals(3, library.refresh(id, text -> {}).indexed());
            version = library.repository().versions().get(id);
        }
        try (var library = new LocalLibrary(db)) {
            var search = new SearchService(library.repository());
            var noChange = library.refresh(id, text -> {});
            assertFalse(noChange.rebuilt());
            assertEquals(0, noChange.indexed());
            assertEquals(version, library.repository().versions().get(id));

            Files.writeString(edit, "现在更新后的文字");
            Files.writeString(root.resolve("新建.txt"), "追加段落");
            Files.delete(remove);
            var update = library.refresh(id, text -> {});
            assertEquals(1, update.added());
            assertEquals(1, update.modified());
            assertEquals(1, update.removed());
            assertEquals(2, update.indexed());
            assertEquals(3, update.count());
            assertNotEquals(version, library.repository().versions().get(id));
            assertEquals(keep, search.byContent("原始段落").getFirst().file().path());
            assertEquals(1, search.byContent("现在").size());
            assertTrue(search.byContent("早期").isEmpty());
            assertTrue(search.byName("删除").isEmpty());
        }
    }

    @Test
    void updatesOnlyReportedSubtreeAndDeduplicatesOverlappingEvents() throws Exception {
        var original = Files.createDirectory(root.resolve("初稿"));
        var note = Files.writeString(original.resolve("笔记.txt"), "开发记录");
        var other = Files.writeString(root.resolve("其他.txt"), "其他来源内容");
        try (var library = new LocalLibrary(db)) {
            long id = library.add("课堂", config);
            library.refresh(id, text -> {});
            var moved = Files.move(original, root.resolve("定稿"));
            var file = moved.resolve(note.getFileName());
            var ignored = Files.writeString(Files.createDirectory(root.resolve("排除")).resolve("秘密.txt"), "私密");
            var generated = Files.writeString(Files.createDirectory(root.resolve("target")).resolve("生成.txt"), "生成");
            var outside = Files.writeString(temp.resolve("越界.txt"), "外部");
            var change = library.update(id, Set.of(original, moved, file, ignored, generated, outside),
                    false, text -> {});
            assertTrue(change.failures().isEmpty());
            assertEquals(1, change.added());
            assertEquals(1, change.removed());
            assertEquals(1, change.indexed());
            assertEquals(2, change.count());
            var search = new SearchService(library.repository());
            assertEquals(file, search.byContent("开发记录").getFirst().file().path());
            assertEquals(other, search.byName("其他").getFirst().path());
            Files.delete(file);
            Files.delete(moved);
            var deleted = library.update(id, Set.of(moved), false, text -> {});
            assertEquals(1, deleted.removed());
            assertEquals(1, deleted.count());
            assertTrue(deleted.failures().isEmpty());
            assertTrue(search.byContent("开发记录").isEmpty());
        }
    }

    @Test
    void directNoticeAndManualRebuildHandleSameSizeSameTimestampEdits() throws Exception {
        Path file = Files.writeString(root.resolve("演示.txt"), "旧文字");
        var time = Files.getLastModifiedTime(file);
        try (var library = new LocalLibrary(db)) {
            long id = library.add("课堂", config);
            library.refresh(id, text -> {});
            var search = new SearchService(library.repository());
            Files.writeString(file, "新文字");
            Files.setLastModifiedTime(file, time);
            var one = library.update(id, Set.of(file), false, text -> {});
            assertEquals(1, one.indexed());
            assertTrue(search.byContent("旧文字").isEmpty());
            assertEquals(1, search.byContent("新文字").size());

            Files.writeString(file, "又变化");
            Files.setLastModifiedTime(file, time);
            var all = library.update(id, Set.of(), true, text -> {});
            assertTrue(all.rebuilt());
            assertEquals(1, all.indexed());
            assertEquals(1, search.byContent("又变化").size());
            assertTrue(search.byContent("新文字").isEmpty());
        }
    }

    @Test
    void keepsUnrelatedFailuresUntilTheirPathIsRechecked() throws Exception {
        var bad = Files.writeString(root.resolve("坏文件.docx"), "无效");
        try (var library = new LocalLibrary(db)) {
            long id = library.add("课堂", config);
            assertEquals(1, library.refresh(id, text -> {}).failures().size());
            var file = Files.writeString(root.resolve("有效.txt"), "文件内容");
            var update = library.update(id, Set.of(file), false, text -> {});
            assertFalse(update.rebuilt());
            assertEquals(1, update.indexed());
            assertEquals(bad, update.failures().getFirst().path());
            assertNull(library.sources().getFirst().updated());
            Files.delete(bad);
            assertTrue(library.update(id, Set.of(bad), false, text -> {}).failures().isEmpty());
            assertNotNull(library.sources().getFirst().updated());
        }
    }

    @Test
    void revokeBeforePublishingAnEditDiscardsTheNewVersion() throws Exception {
        Path file = Files.writeString(root.resolve("笔记.txt"), "初稿");
        try (var library = new LocalLibrary(db)) {
            long id = library.add("课堂", config);
            library.refresh(id, text -> {});
            Files.writeString(file, "修改后的段落");
            assertThrows(CancellationException.class, () -> library.update(id, Set.of(file), false, text -> {
                if (text.contains("正文")) {
                    try {
                        library.pause(id, true);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
            }));
            assertTrue(library.sources().getFirst().paused());
            assertNull(library.repository().versions().get(id));
            assertTrue(new SearchService(library.repository()).byContent("修改").isEmpty());
            assertEquals("修改后的段落", Files.readString(file));
        }
    }
}
