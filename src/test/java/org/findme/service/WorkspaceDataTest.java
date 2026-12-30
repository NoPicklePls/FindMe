package org.findme.service;

import org.findme.model.FileMetadata;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.Origin;
import org.findme.storage.WorkspaceCatalog.Tag;
import org.findme.storage.WorkspaceCatalog.View;
import org.findme.storage.WorkspaceStore.Workspace;
import org.findme.workspace.FileClassifier.Category;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkspaceDataTest {
    private final Workspace course = new Workspace(1, "课设"), review = new Workspace(2, "复习");
    private final Tag week = new Tag(1, 0, "本周"), local = new Tag(2, 1, "本周");
    private final FileMetadata file = FileMetadata.of(Path.of("Main.java"), 10, Instant.EPOCH, Instant.EPOCH);
    private final Item child = new Item(1, file, 12, Origin.AUTO, Set.of(1L, 2L), "a");
    private final Item unfiled = new Item(1,
            FileMetadata.of(Path.of("笔记.md"), 20, Instant.EPOCH, Instant.EPOCH),
            0, Origin.PENDING, Set.of(), "b");
    private final Item shared = new Item(2, file, 0, Origin.MANUAL, Set.of(1L), "c");
    private final View first = new View(List.of(new Category(11, 0, "代码"), new Category(12, 11, "源码")),
            List.of(week, local), List.of(child, unfiled));
    private final View second = new View(List.of(), List.of(week), List.of(shared));
    private final WorkspaceData data = new WorkspaceData(List.of(course, review), course, Map.of(1L, first, 2L, second), List.of());

    @Test void parentIncludesItsChildrenAndSearchStaysInScope() {
        assertEquals(List.of(child), data.filter(11, null, " MAIN "));
        assertEquals(List.of(child), data.filter(12, null, ""));
        assertEquals("代码 / 源码", data.location(child));
        assertEquals(List.of(unfiled), data.filter(0, null, ""));
        assertEquals(List.of(), data.filter(11, null, "笔记"));
        assertEquals(List.of(child, unfiled), data.filter(-1, null, ""));
    }

    @Test void onlyGlobalTagShowsBothLinksWithSeparateCategories() {
        assertEquals(List.of(child), data.filter(-1, local, ""));
        assertEquals(List.of(child, shared), data.filter(-1, week, "java"));
        assertEquals("未分类", data.location(shared));
    }

    @Test void canTypeAsOtherWorkspacesLoad() {
        var loading = new WorkspaceData(data.spaces(), course, Map.of(1L, first), List.of());
        assertEquals(List.of(child), loading.filter(-1, week, "ma"));
    }
}
