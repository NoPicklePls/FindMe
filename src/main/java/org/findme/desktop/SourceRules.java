package org.findme.desktop;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.TreeMap;

/** 表单草稿只处理路径，不打开文件。取消时丢弃草稿即可。 */
final class SourceRules {
    private final Path root;
    private final Map<Path, AccessLevel> rules = new TreeMap<>();

    SourceRules(Path root, ScanSource existing) {
        this.root = root.toAbsolutePath().normalize();
        if (existing != null) {
            rules.putAll(existing.directoryLevels());
            existing.exclusions().forEach(path -> rules.put(path, AccessLevel.NONE));
        }
    }

    Map<Path, AccessLevel> entries() {
        return Collections.unmodifiableMap(rules);
    }

    void remove(Path path) {
        rules.remove(path);
    }

    void add(String value, AccessLevel level) {
        Path path;
        try {
            path = Path.of(value);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("路径格式无效，请重新选择。");
        }
        if (!path.normalize().equals(path) || path.startsWith("..")) {
            throw new IllegalArgumentException("路径不能包含 . 或 .. 路径段。");
        }
        if (path.getRoot() != null) {
            if (!path.startsWith(root)) throw new IllegalArgumentException("请在当前来源内选择。");
            path = root.relativize(path);
        }
        if (path.toString().isBlank()) throw new IllegalArgumentException("请指定来源内的文件或子目录。");
        if (rules.putIfAbsent(path, level) != null) {
            throw new IllegalArgumentException("此路径已有规则，请先移除旧规则。");
        }
    }

    ScanSource build(AccessLevel level, boolean skipDefaults) {
        var overrides = new HashMap<Path, AccessLevel>();
        var exclusions = new HashSet<Path>();
        rules.forEach((path, access) -> {
            if (access == AccessLevel.NONE) exclusions.add(path);
            else overrides.put(path, access);
        });
        return new ScanSource(root, level, overrides, exclusions, skipDefaults);
    }
}
