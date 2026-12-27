package org.findme.search;

import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** 只读查重。大小、摘要用于筛选，逐字节相同才归入同一组。摘要只在本轮内存中使用。 */
public final class DuplicateFinder {
    private static final int BLOCK_BYTES = 64 * 1024;
    private final ScanRepository repository;
    private final BooleanSupplier cancelled;

    public record Failure(FileMetadata file, String message) {}

    /** eligible 包含已授权且仍在索引中的所有不同路径，包括大小唯一、无需读取的文件。 */
    public record Report(List<List<FileMetadata>> groups, int eligible, List<Failure> failures) {
        public Report {
            groups = groups.stream().map(List::copyOf).toList();
            failures = List.copyOf(failures);
        }
    }

    public DuplicateFinder(ScanRepository repository, BooleanSupplier cancelled) {
        this.repository = repository;
        this.cancelled = cancelled;
    }

    public Report find(List<FileMetadata> files) throws SQLException {
        var scope = new ComparisonScope(repository, cancelled);
        var failures = new ArrayList<Failure>();
        var sources = scope.candidates(files, failures);
        var bySize = new LinkedHashMap<Long, List<FileMetadata>>();
        for (var file : sources.keySet()) {
            bySize.computeIfAbsent(file.sizeBytes(), size -> new ArrayList<>()).add(file);
        }

        var groups = new ArrayList<List<FileMetadata>>();
        byte[] buffer = new byte[BLOCK_BYTES];
        for (var bucket : bySize.values()) {
            ComparisonScope.checkCancelled(cancelled);
            if (bucket.size() < 2) continue;
            var byDigest = new LinkedHashMap<String, List<FileMetadata>>();
            for (var file : bucket) {
                try {
                    ContentReader.checkUnchanged(sources.get(file), file);
                    scope.requireCurrent();
                    String key = digest(file, buffer);
                    ContentReader.checkUnchanged(sources.get(file), file);
                    byDigest.computeIfAbsent(key, hash -> new ArrayList<>()).add(file);
                } catch (IOException | SecurityException e) {
                    failures.add(failure(file, e));
                }
            }
            for (var matches : byDigest.values()) {
                if (matches.size() > 1) groups.addAll(confirm(matches, sources, scope, failures));
            }
        }

        // 后续大文件读取期间，之前的文件也可能已被删除、移动或重写。
        for (var group : groups) {
            group.removeIf(file -> !unchanged(file, sources.get(file), failures));
        }
        groups.removeIf(group -> group.size() < 2);
        scope.requireCurrent();
        return new Report(groups, sources.size(), failures);
    }

    private String digest(FileMetadata file, byte[] buffer) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 Java 环境不支持 SHA-256", e);
        }
        try (var input = Files.newInputStream(file.path(), LinkOption.NOFOLLOW_LINKS)) {
            long remaining = file.sizeBytes();
            while (remaining > 0) {
                ComparisonScope.checkCancelled(cancelled);
                int count = readBlock(input, buffer, remaining);
                digest.update(buffer, 0, count);
                remaining -= count;
            }
            checkEnd(input);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // 每组保留一份代表文件。即使两份不同内容得到相同摘要，也会分开。
    private List<List<FileMetadata>> confirm(List<FileMetadata> matches, Map<FileMetadata, ScanSource> sources,
                                             ComparisonScope scope, List<Failure> failures) throws SQLException {
        var groups = new ArrayList<List<FileMetadata>>();
        for (var file : matches) {
            try {
                ContentReader.checkUnchanged(sources.get(file), file);
                boolean matched = false;
                for (var group : groups) {
                    while (!group.isEmpty() && !unchanged(group.getFirst(), sources.get(group.getFirst()), failures)) {
                        group.removeFirst();
                    }
                    if (group.isEmpty()) continue;
                    scope.requireCurrent();
                    if (sameBytes(group.getFirst(), file, cancelled)) {
                        group.add(file);
                        matched = true;
                        break;
                    }
                }
                if (!matched) groups.add(new ArrayList<>(List.of(file)));
            } catch (IOException | SecurityException e) {
                failures.add(failure(file, e));
            }
        }
        return groups;
    }

    /** 调用方先核对双方的读取授权、索引及磁盘属性，结束后再复核。 */
    static boolean sameBytes(FileMetadata first, FileMetadata second, BooleanSupplier cancelled) throws IOException {
        ComparisonScope.checkCancelled(cancelled);
        if (first.sizeBytes() != second.sizeBytes()) return false;
        long remaining = first.sizeBytes();
        byte[] left = new byte[(int) Math.min(BLOCK_BYTES, remaining)];
        byte[] right = new byte[left.length];
        try (var a = Files.newInputStream(first.path(), LinkOption.NOFOLLOW_LINKS);
             var b = Files.newInputStream(second.path(), LinkOption.NOFOLLOW_LINKS)) {
            while (remaining > 0) {
                ComparisonScope.checkCancelled(cancelled);
                int count = readBlock(a, left, remaining);
                readBlock(b, right, remaining);
                if (!Arrays.equals(left, 0, count, right, 0, count)) return false;
                remaining -= count;
            }
            checkEnd(a);
            checkEnd(b);
            return true;
        }
    }

    private static int readBlock(InputStream input, byte[] buffer, long remaining) throws IOException {
        int count = (int) Math.min(remaining, buffer.length);
        if (input.readNBytes(buffer, 0, count) != count) throw new IOException("文件长度已变");
        return count;
    }

    private static void checkEnd(InputStream input) throws IOException {
        if (input.read() != -1) throw new IOException("文件长度已变");
    }

    private boolean unchanged(FileMetadata file, ScanSource source, List<Failure> failures) {
        ComparisonScope.checkCancelled(cancelled);
        try {
            ContentReader.checkUnchanged(source, file);
            return true;
        } catch (IOException | SecurityException e) {
            failures.add(failure(file, e));
            return false;
        }
    }

    private static Failure failure(FileMetadata file, Exception error) {
        String message = switch (error) {
            case NoSuchFileException ignored -> "文件已移动或删除";
            case AccessDeniedException ignored -> "文件不可读";
            case SecurityException ignored -> "没有访问权限";
            default -> "文件发生变化或无法读取，请刷新后重试";
        };
        return new Failure(file, message);
    }
}
