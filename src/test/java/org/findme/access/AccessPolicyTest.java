package org.findme.access;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.findme.access.AccessLevel.CONTENT;
import static org.findme.access.AccessLevel.METADATA;
import static org.findme.access.AccessLevel.NONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AccessPolicyTest {
    // 仅构造路径，授权判断无需在磁盘上创建这些文件。
    private final Path root = Path.of("测试来源", "学习资料").toAbsolutePath();

    @Test
    void defaultsToMetadataWithinTheSourceOnly() {
        ScanSource source = new ScanSource(root);

        assertEquals(METADATA, AccessPolicy.forDirectory(source, root));
        assertEquals(METADATA, AccessPolicy.forFile(source, root.resolve("Java/笔记.txt")));
        assertEquals(NONE, AccessPolicy.forFile(source, root.resolveSibling("学习资料备份/笔记.txt")));
        assertEquals(NONE, AccessPolicy.forDirectory(source, root.resolve("Java/../../其他")));
    }

    @Test
    void closestDirectoryRuleCanRaiseOrLowerAccess() {
        ScanSource source = new ScanSource(root, METADATA, Map.of(
                Path.of("Java"), CONTENT,
                Path.of("Java/草稿"), METADATA), Set.of(), true);

        assertEquals(CONTENT, AccessPolicy.forDirectory(source, root.resolve("Java")));
        assertEquals(CONTENT, AccessPolicy.forFile(source, root.resolve("Java/实验/笔记.txt")));
        assertEquals(METADATA, AccessPolicy.forFile(source, root.resolve("Java/草稿/笔记.txt")));
        assertEquals(METADATA, AccessPolicy.forFile(source, root.resolve("JavaScript/笔记.txt")));
    }

    @Test
    void exclusionsOverrideNestedGrantsAndRespectPathBoundaries() {
        ScanSource source = new ScanSource(root, CONTENT, Map.of(Path.of("私人/笔记"), CONTENT),
                Set.of(Path.of("私人"), Path.of("成绩单.xlsx")), false);

        assertEquals(NONE, AccessPolicy.forDirectory(source, root.resolve("私人/笔记")));
        assertEquals(NONE, AccessPolicy.forFile(source, root.resolve("私人/笔记/日记.txt")));
        assertEquals(NONE, AccessPolicy.forFile(source, root.resolve("成绩单.xlsx")));
        assertEquals(CONTENT, AccessPolicy.forFile(source, root.resolve("私人备份/成绩单.xlsx")));
        assertEquals(CONTENT, AccessPolicy.forFile(source, root.resolve("成绩单.xlsx.bak")));
    }

    @Test
    void disabledSourceBlocksItsChildGrants() {
        ScanSource source = new ScanSource(root, NONE, Map.of(Path.of("Java"), CONTENT), Set.of(), true);

        assertEquals(NONE, AccessPolicy.forDirectory(source, root));
        assertEquals(NONE, AccessPolicy.forFile(source, root.resolve("Java/报告.docx")));
    }

    @ParameterizedTest
    @ValueSource(strings = {".git", ".idea", "node_modules", "target"})
    void defaultFiltersApplyOnlyToDirectoriesAndCanBeDisabled(String name) {
        Path entry = root.resolve("项目").resolve(name);
        ScanSource source = new ScanSource(root);
        ScanSource unfiltered = new ScanSource(root, METADATA, Map.of(), Set.of(), false);

        assertEquals(NONE, AccessPolicy.forDirectory(source, entry));
        assertEquals(NONE, AccessPolicy.forFile(source, entry.resolve("子目录/文件")));
        assertEquals(METADATA, AccessPolicy.forFile(source, entry));
        assertEquals(METADATA, AccessPolicy.forFile(unfiltered, entry.resolve("子目录/文件")));
    }

    @Test
    void rejectsEmptyAbsoluteAndEscapingRules() {
        for (Path invalid : List.of(Path.of(""), root.resolve("Java"), Path.of("../其他"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ScanSource(root, METADATA, Map.of(invalid, CONTENT), Set.of(), true));
            assertThrows(IllegalArgumentException.class,
                    () -> new ScanSource(root, METADATA, Map.of(), Set.of(invalid), true));
        }
    }

    @Test
    void modifyingTheOriginalCollectionsCannotChangeExistingPermissions() {
        var levels = new HashMap<Path, AccessLevel>();
        var exclusions = new HashSet<Path>();
        exclusions.add(Path.of("私人"));
        ScanSource source = new ScanSource(root, METADATA, levels, exclusions, true);

        levels.put(Path.of("Java"), CONTENT);
        exclusions.clear();
        assertEquals(METADATA, AccessPolicy.forFile(source, root.resolve("Java/报告.docx")));
        assertEquals(NONE, AccessPolicy.forDirectory(source, root.resolve("私人")));
        assertThrows(UnsupportedOperationException.class, () -> source.directoryLevels().put(Path.of("Java"), CONTENT));
        assertThrows(UnsupportedOperationException.class, () -> source.exclusions().clear());
    }
}
