package org.findme.desktop;

import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.findme.access.AccessLevel.CONTENT;
import static org.findme.access.AccessLevel.METADATA;
import static org.findme.access.AccessLevel.NONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SourceRulesTest {
    private final Path root = Path.of("测试来源").toAbsolutePath();

    @Test
    void convertsChooserSelectionsAndPreservesManualExclusions() {
        var draft = new SourceRules(root, null);
        draft.add(root.resolve("文档").toString(), CONTENT);
        draft.add("文档/草稿", NONE);
        draft.add("文档/笔记.txt", NONE);
        draft.add("文档/参考书", METADATA);

        var source = draft.build(METADATA, true);
        assertEquals(CONTENT, AccessPolicy.forFile(source, root.resolve("文档/课程.txt")));
        assertEquals(NONE, AccessPolicy.forFile(source, root.resolve("文档/草稿/课程.txt")));
        assertEquals(NONE, AccessPolicy.forFile(source, root.resolve("文档/笔记.txt")));
        assertEquals(METADATA, AccessPolicy.forFile(source, root.resolve("文档/参考书/课程.txt")));
    }

    @Test
    void rejectsRootTraversalAndRepeatedChoicesWithoutChangingEarlierRules() {
        var draft = new SourceRules(root, null);
        draft.add("排除", NONE);
        for (String path : new String[]{"", " ", ".", "../别处", "a/../b", root.toString(),
                root.resolveSibling("测试来源2").toString(), root.resolve("排除").toString()}) {
            assertThrows(IllegalArgumentException.class, () -> draft.add(path, CONTENT));
        }
        assertEquals(Map.of(Path.of("排除"), NONE), draft.entries());
    }

    @Test
    void editingDraftDoesNotChangeOriginalPermission() {
        var path = Path.of("作业");
        var original = new ScanSource(root, CONTENT, Map.of(path, METADATA), Set.of(Path.of("备份")), false);
        var draft = new SourceRules(root, original);
        assertEquals(original, draft.build(CONTENT, false));
        draft.remove(path);
        draft.add(path.toString(), NONE);
        assertEquals(METADATA, AccessPolicy.forDirectory(original, root.resolve(path)));
        assertEquals(NONE, AccessPolicy.forDirectory(draft.build(CONTENT, false), root.resolve(path)));
    }
}
