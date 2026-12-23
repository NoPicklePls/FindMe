package org.findme.scanner;

import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.abort;

class DirectoryScannerTest {
    @TempDir
    Path tempDir;

    @Test
    void scansEveryLevelAndKeepsSameNamesAtDifferentPaths() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("课程 资料"));
        Path nested = Files.createDirectories(root.resolve("Java/实验一/初稿"));
        Path first = Files.writeString(root.resolve("报告.TXT"), "甲");
        Path second = Files.writeString(nested.resolve("报告.TXT"), "乙");
        Path video = Files.createFile(nested.resolve("课堂录屏.MP4"));
        Path noExtension = Files.createFile(root.resolve("README"));
        Files.createDirectory(root.resolve("空目录"));
        Files.createFile(tempDir.resolve("范围之外.pdf"));

        ScanResult result = DirectoryScanner.scan(root);

        // 文件系统不保证列出顺序，按完整路径核对每条记录。
        assertEquals(4, result.files().size());
        for (Path file : List.of(first, second, video, noExtension)) {
            assertTrue(result.files().contains(FileMetadataReader.read(file)));
        }
        assertTrue(result.skipped().isEmpty());
        assertTrue(result.failures().isEmpty());
    }

    @Test
    void emptyDirectorySucceedsWithoutFilesOrErrors() throws IOException {
        ScanResult result = DirectoryScanner.scan(tempDir);

        assertTrue(result.files().isEmpty());
        assertTrue(result.skipped().isEmpty());
        assertTrue(result.failures().isEmpty());
    }

    @Test
    void rescanningDeepFoldersDoesNotMixResults() throws IOException {
        Path nested = tempDir;
        for (int i = 0; i < 32; i++) {
            nested = Files.createDirectory(nested.resolve("d"));
        }
        Path file = Files.createFile(nested.resolve("笔记.md"));
        ScanResult first = DirectoryScanner.scan(tempDir);
        Files.delete(file);
        ScanResult second = DirectoryScanner.scan(tempDir);

        assertEquals(1, first.files().size());
        assertEquals(file, first.files().getFirst().path());
        assertTrue(second.files().isEmpty());
        assertTrue(second.failures().isEmpty());
    }

    @Test
    void rejectsMissingRootAndFileAsRoot() throws IOException {
        Path file = Files.createFile(tempDir.resolve("文件.txt"));

        assertThrows(NoSuchFileException.class, () -> DirectoryScanner.scan(tempDir.resolve("不存在")));
        assertThrows(NotDirectoryException.class, () -> DirectoryScanner.scan(file));
    }

    @Test
    void recordsDisappearingEntriesAndContinuesWithRemainingDirectory() throws IOException {
        Path file = Files.createFile(tempDir.resolve("已删除.txt"));
        Path directory = Files.createDirectory(tempDir.resolve("已删除目录"));
        Path remaining = Files.createDirectory(tempDir.resolve("保留目录"));
        Path kept = Files.createFile(remaining.resolve("仍然存在.txt"));

        // 模拟已列出路径，但轮到读取属性时文件和子目录已消失。
        var pending = new ArrayDeque<>(List.of(file, directory, remaining));
        Files.delete(file);
        Files.delete(directory);
        ScanResult result = DirectoryScanner.scanPending(pending);

        assertEquals(List.of(new ScanResult.Failure(file, "文件或目录已不存在"),
                new ScanResult.Failure(directory, "文件或目录已不存在")), result.failures());
        assertEquals(List.of(FileMetadataReader.read(kept)), result.files());
        assertTrue(result.skipped().isEmpty());
    }

    @Test
    void doesNotEnterLinksOrAcceptLinkedRoots() throws IOException {
        Path root = Files.createDirectory(tempDir.resolve("扫描目录"));
        Path outside = Files.createDirectory(tempDir.resolve("其他目录"));
        Path nested = Files.createDirectory(outside.resolve("子目录"));
        Path file = Files.createFile(nested.resolve("外部文件.txt"));
        Path directoryLink = root.resolve("目录链接");
        Path fileLink = root.resolve("文件链接");
        try {
            Files.createSymbolicLink(directoryLink, outside);
            Files.createSymbolicLink(fileLink, file);
        } catch (UnsupportedOperationException | FileSystemException e) {
            abort("当前环境无法创建符号链接，跳过此用例。" + e.getMessage());
        }

        ScanResult result = DirectoryScanner.scan(root);

        assertTrue(result.files().isEmpty());
        assertEquals(2, result.skipped().size());
        assertTrue(result.skipped().containsAll(List.of(directoryLink, fileLink)));
        assertTrue(result.failures().isEmpty());
        assertThrows(NotDirectoryException.class, () -> DirectoryScanner.scan(directoryLink));
        assertThrows(NotDirectoryException.class, () -> DirectoryScanner.scan(directoryLink.resolve("子目录")));
    }
}
