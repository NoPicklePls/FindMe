package org.findme.access;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/** 仅根据路径和授权设置判断权限，不访问文件系统。链接检查由扫描器执行。 */
public final class AccessPolicy {
    private static final Set<String> DEFAULT_DIRECTORIES =
            Set.of(".git", ".idea", "node_modules", "target");

    private AccessPolicy() {
    }

    public static AccessLevel forFile(ScanSource source, Path file) {
        return resolve(source, file, false);
    }

    public static AccessLevel forDirectory(ScanSource source, Path directory) {
        return resolve(source, directory, true);
    }

    private static AccessLevel resolve(ScanSource source, Path path, boolean directory) {
        Path target = path.normalize();
        if (source.level() == AccessLevel.NONE || !target.startsWith(source.root())) {
            return AccessLevel.NONE;
        }
        if (target.equals(source.root())) {
            return directory ? source.level() : AccessLevel.NONE;
        }

        Path relative = source.root().relativize(target);
        if (source.exclusions().contains(relative)) {
            return AccessLevel.NONE;
        }

        // 从最近的目录向上找。即使已找到权限，也要继续检查上级排除项。
        AccessLevel nearest = null;
        Path parent = directory ? relative : relative.getParent();
        while (parent != null) {
            String name = parent.getFileName().toString().toLowerCase(Locale.ROOT);
            if (source.exclusions().contains(parent)
                    || (source.skipDefaultDirectories() && DEFAULT_DIRECTORIES.contains(name))) {
                return AccessLevel.NONE;
            }
            if (nearest == null) {
                nearest = source.directoryLevels().get(parent);
            }
            parent = parent.getParent();
        }
        return nearest == null ? source.level() : nearest;
    }
}
