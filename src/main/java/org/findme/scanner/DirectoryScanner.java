package org.findme.scanner;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.IntConsumer;

/** 单线程遍历指定目录的所有层级，只收集文件属性。 */
public final class DirectoryScanner {
    private DirectoryScanner() {
    }

    /**
     * 根目录无效或无法列出时直接报错。子项的失败记录在结果中，不中断其他分支。
     * 仅接受明确配置的来源，不向外提供绕过规则的路径入口。
     */
    public static ScanResult scan(ScanSource source) throws IOException {
        return scan(source, count -> {});
    }

    /** 每收录 200 个文件更新一次，准确的最终数量由 ScanResult 返回。 */
    public static ScanResult scan(ScanSource source, IntConsumer progress) throws IOException {
        checkCancelled();
        Path start = source.root();
        if (AccessPolicy.forDirectory(source, start) == AccessLevel.NONE) {
            throw new AccessDeniedException(start.toString());
        }
        FileMetadataReader.checkDirectoryChain(start);
        Deque<Path> pending = new ArrayDeque<>();
        addChildren(start, pending);
        return scanPending(source, pending, progress, false);
    }

    // 待处理栈只存路径，抛出读取异常时仍可继续处理其余条目。
    static ScanResult scanPending(ScanSource source, Deque<Path> pending) {
        return scanPending(source, pending, count -> {}, false);
    }

    static ScanResult scanPending(ScanSource source, Deque<Path> pending, IntConsumer progress,
                                  boolean fromWatcher) {
        List<FileMetadata> files = new ArrayList<>();
        List<Path> skipped = new ArrayList<>();
        List<ScanResult.Failure> failures = new ArrayList<>();

        while (!pending.isEmpty()) {
            checkCancelled();
            Path path = pending.pop();
            // 手动排除和越界先于属性读取。目录名过滤在确认条目类型后才执行。
            if (AccessPolicy.forFile(source, path) == AccessLevel.NONE) {
                skipped.add(path);
                continue;
            }
            try {
                FileMetadataReader.checkDirectoryChain(path.getParent());
                BasicFileAttributes attributes = FileMetadataReader.readAttributes(path);
                if (FileMetadataReader.isPlainDirectory(attributes)
                        && AccessPolicy.forDirectory(source, path) != AccessLevel.NONE) {
                    addChildren(path, pending);
                } else if (attributes.isRegularFile()) {
                    // 使用授权目录原有拼写，确保 SQLite 还原的绝对路径与正文索引一致。
                    files.add(FileMetadataReader.fromAttributes(path, attributes));
                    if (files.size() % 200 == 0) progress.accept(files.size());
                } else {
                    skipped.add(path);
                }
            } catch (IOException e) {
                // 变更通知和实际访问之间，条目可能已经被移走或删除。
                if (fromWatcher && e instanceof NoSuchFileException) continue;
                failures.add(new ScanResult.Failure(path, reasonFor(e)));
            }
        }
        return new ScanResult(files, skipped, failures);
    }

    private static void addChildren(Path directory, Deque<Path> pending) throws IOException {
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            FileMetadataReader.checkDirectoryChain(directory);
            for (Path child : children) {
                checkCancelled();
                pending.push(child);
            }
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("扫描已取消");
        }
    }

    private static String reasonFor(IOException e) {
        if (e instanceof NoSuchFileException) {
            return "文件或目录已不存在";
        }
        if (e instanceof AccessDeniedException) {
            return "没有访问权限";
        }
        return e.toString();
    }
}
