package org.findme.search;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.storage.ScanRepository;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** 一次手动比较的范围。只采用当前结果中的授权记录，不根据用户传入的路径直接读盘。 */
final class ComparisonScope {
    private final ScanRepository repository;
    private final BooleanSupplier cancelled;
    private final Map<Long, String> versions;

    ComparisonScope(ScanRepository repository, BooleanSupplier cancelled) throws SQLException {
        this.repository = repository;
        this.cancelled = cancelled;
        checkCancelled(cancelled);
        versions = repository.versions();
    }

    Map<FileMetadata, ScanSource> candidates(List<FileMetadata> files, List<DuplicateFinder.Failure> failures)
            throws SQLException {
        var sources = repository.sources();
        var seen = new HashSet<Path>();
        var selected = new LinkedHashMap<FileMetadata, ScanSource>();
        var names = new HashMap<Long, Set<String>>();
        for (var file : files) {
            checkCancelled(cancelled);
            Path path = file.path();
            if (!path.isAbsolute() || !path.equals(path.normalize()) || !seen.add(path)) continue;
            for (var entry : sources.entrySet()) {
                if (AccessPolicy.forFile(entry.getValue(), path) == AccessLevel.CONTENT) {
                    selected.put(file, entry.getValue());
                    names.computeIfAbsent(entry.getKey(), id -> new HashSet<>()).add(file.fileName());
                    break;
                }
            }
        }

        // 每个相关来源只读一次。完整属性要一致，同名、不同目录的另一份文件不能替代所选项。
        var indexed = new HashSet<FileMetadata>();
        for (var entry : names.entrySet()) {
            indexed.addAll(repository.files(entry.getKey(), entry.getValue()::contains, cancelled));
        }
        selected.keySet().removeIf(file -> {
            if (indexed.contains(file)) return false;
            failures.add(new DuplicateFinder.Failure(file, "索引记录已失效，请刷新后重试"));
            return true;
        });
        requireCurrent();
        return selected;
    }

    void requireCurrent() throws SQLException {
        checkCancelled(cancelled);
        // 来源授权变化会换编号，重新扫描会换版本。两者都需要放弃旧结果。
        if (!versions.equals(repository.versions())) {
            throw new CancellationException("文件库已更新，请重新比较");
        }
    }

    static void checkCancelled(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
            throw new CancellationException("比较已取消");
        }
    }
}
