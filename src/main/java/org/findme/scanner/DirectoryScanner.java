package org.findme.scanner;

import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** 单线程遍历指定目录的所有层级，只收集文件属性。 */
public final class DirectoryScanner {
    private DirectoryScanner() {
    }

    /**
     * 根目录无效或无法列出时直接报错。子项的失败记录在结果中，不中断其他分支。
     * 调用方负责确定允许扫描的范围。
     */
    public static ScanResult scan(Path root) throws IOException {
        if (root.toString().isEmpty()) {
            throw new IllegalArgumentException("扫描目录不能为空");
        }
        Path start = root.toAbsolutePath().normalize();
        // 从上到下检查，避免选定的目录本身位于链接之下。
        Path current = start.getRoot();
        for (Path name : start) {
            current = current.resolve(name);
            if (!isPlainDirectory(FileMetadataReader.readAttributes(current))) {
                throw new NotDirectoryException(current.toString());
            }
        }

        Deque<Path> pending = new ArrayDeque<>();
        addChildren(start, pending);
        return scanPending(pending);
    }

    // 待处理栈只存路径，抛出读取异常时仍可继续处理其余条目。
    static ScanResult scanPending(Deque<Path> pending) {
        List<FileMetadata> files = new ArrayList<>();
        List<Path> skipped = new ArrayList<>();
        List<ScanResult.Failure> failures = new ArrayList<>();

        while (!pending.isEmpty()) {
            Path path = pending.pop();
            try {
                BasicFileAttributes attributes = FileMetadataReader.readAttributes(path);
                if (isPlainDirectory(attributes)) {
                    addChildren(path, pending);
                } else if (attributes.isRegularFile()) {
                    files.add(FileMetadataReader.fromAttributes(path, attributes));
                } else {
                    skipped.add(path);
                }
            } catch (IOException e) {
                failures.add(new ScanResult.Failure(path, reasonFor(e)));
            }
        }
        return new ScanResult(files, skipped, failures);
    }

    private static boolean isPlainDirectory(BasicFileAttributes attributes) {
        // Windows 目录联接可能同时被标为目录和特殊文件，打开前必须先判断。
        return attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther();
    }

    private static void addChildren(Path directory, Deque<Path> pending) throws IOException {
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                pending.push(child);
            }
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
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
