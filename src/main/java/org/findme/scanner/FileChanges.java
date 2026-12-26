package org.findme.scanner;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;

/** 对比磁盘和当前记录。空路径集合表示检查整个来源，局部检查只会移除指定子树的旧记录。 */
public record FileChanges(List<FileMetadata> changed, Set<Path> removed, int added, int modified,
                          int total, int skipped, List<ScanResult.Failure> failures) {
    public static FileChanges collect(ScanSource source, List<FileMetadata> before, Set<Path> notices,
                                      List<ScanResult.Failure> previousFailures, boolean rebuild,
                                      IntConsumer progress) throws IOException {
        boolean full = rebuild || notices.isEmpty() || notices.contains(source.root());
        var scope = new HashSet<Path>();
        if (!full) {
            for (Path path : notices) {
                if (path.isAbsolute() && path.equals(path.normalize())
                        && AccessPolicy.forFile(source, path) != AccessLevel.NONE) scope.add(path);
            }
            // 目录与其中的文件同时有通知时，只扫描最上层目录一次。
            scope.removeIf(path -> covered(scope, path.getParent()));
        }
        var scan = full ? DirectoryScanner.scan(source, progress)
                : DirectoryScanner.scanPending(source, new ArrayDeque<>(scope), progress, true);

        var failures = new ArrayList<>(scan.failures());
        var retry = new HashSet<Path>();
        for (var failure : previousFailures) {
            if (full || covered(scope, failure.path())) retry.add(failure.path());
            else failures.add(failure);
        }

        // 使用原始拼写作为键，保留 Windows 上仅改变大小写的重命名。
        var old = new HashMap<String, FileMetadata>();
        for (var file : before) {
            if (full || covered(scope, file.path())) old.put(file.path().toString(), file);
        }
        int added = 0, modified = 0;
        var changed = new ArrayList<FileMetadata>();
        for (var file : scan.files()) {
            var previous = old.remove(file.path().toString());
            boolean modifiedOnDisk = !file.equals(previous) || notices.contains(file.path());
            if (previous == null) added++;
            else if (modifiedOnDisk) modified++;
            // 编辑器可能保留大小和时间。收到具体文件的通知时，仍然重读这一个文件。
            if (rebuild || modifiedOnDisk || retry.contains(file.path())) changed.add(file);
        }
        var removed = new HashSet<Path>();
        for (var file : old.values()) removed.add(file.path());
        return new FileChanges(List.copyOf(changed), Set.copyOf(removed), added, modified,
                before.size() + added - removed.size(), scan.skipped().size(), List.copyOf(failures));
    }

    private static boolean covered(Set<Path> scope, Path target) {
        for (Path path = target; path != null; path = path.getParent()) {
            if (scope.contains(path)) return true;
        }
        return false;
    }
}
