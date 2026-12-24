package org.findme.access;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 一个来源的不可变授权设置。子目录规则和排除项都使用相对根目录的路径。 */
public record ScanSource(Path root, AccessLevel level, Map<Path, AccessLevel> directoryLevels,
                         Set<Path> exclusions, boolean skipDefaultDirectories) {
    public ScanSource(Path root) {
        this(root, AccessLevel.METADATA, Map.of(), Set.of(), true);
    }

    public ScanSource {
        if (root.toString().isBlank()) {
            throw new IllegalArgumentException("来源目录不能为空");
        }
        root = root.toAbsolutePath().normalize();
        Objects.requireNonNull(level);
        directoryLevels = Map.copyOf(directoryLevels);
        exclusions = Set.copyOf(exclusions);
        for (var entry : directoryLevels.entrySet()) {
            checkRelativePath(entry.getKey());
            if (entry.getValue() == AccessLevel.NONE) {
                throw new IllegalArgumentException("禁止访问的子目录请加入排除项");
            }
        }
        exclusions.forEach(ScanSource::checkRelativePath);
    }

    private static void checkRelativePath(Path path) {
        if (path.getRoot() != null || path.toString().isBlank() || path.startsWith("..")
                || !path.equals(path.normalize())) {
            throw new IllegalArgumentException("规则必须使用来源下的相对路径，不能含 . 或 .. 路径段");
        }
    }
}
