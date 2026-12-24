package org.findme.scanner;

import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.abort;

class FileMetadataReaderTest {
    @TempDir
    Path tempDir;

    @Test
    void readsBasicInformationWithoutChangingTheFile() throws IOException {
        Path file = tempDir.resolve("Java 实验报告.DOCX");
        Files.write(file, new byte[]{1, 2, 3, 4});
        Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2025-01-02T03:04:05Z")));
        BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class);

        FileMetadata metadata = FileMetadataReader.read(new ScanSource(tempDir), file);

        assertEquals(file.toAbsolutePath(), metadata.path());
        assertEquals("Java 实验报告.DOCX", metadata.fileName());
        assertEquals("docx", metadata.extension());
        assertEquals(4L, metadata.sizeBytes());
        assertEquals(before.creationTime().toInstant(), metadata.creationTime());
        assertEquals(before.lastModifiedTime().toInstant(), metadata.lastModifiedTime());
        assertEquals(before.size(), Files.size(file));
        assertEquals(before.lastModifiedTime(), Files.getLastModifiedTime(file));
    }

    @ParameterizedTest
    @CsvSource({
            "课堂录屏.MP4, mp4",
            "Main.java, java",
            "资料备份.TAR.GZ, gz",
            "样例.自定义, 自定义",
            "README, ''",
            ".gitignore, ''",
            ".env.LOCAL, local"
    })
    void acceptsEmptyFilesRegardlessOfExtension(String name, String expected) throws IOException {
        Path folder = Files.createDirectory(tempDir.resolve("目录.v1"));
        Path file = Files.createFile(folder.resolve(name));

        FileMetadata metadata = FileMetadataReader.read(new ScanSource(tempDir), file);

        assertEquals(name, metadata.fileName());
        assertEquals(expected, metadata.extension());
        assertEquals(0L, metadata.sizeBytes());
    }

    @Test
    void missingFileKeepsTheOriginalException() {
        Path missing = tempDir.resolve("不存在.txt");
        assertThrows(NoSuchFileException.class, () -> FileMetadataReader.read(new ScanSource(tempDir), missing));
    }

    @Test
    void rejectsDirectoriesEvenWhenTheirNamesHaveExtensions() throws IOException {
        Path folder = Files.createDirectory(tempDir.resolve("目录.pdf"));
        assertThrows(FileSystemException.class, () -> FileMetadataReader.read(new ScanSource(tempDir), folder));
    }

    @Test
    void rejectsSymbolicLinksToRegularFiles() throws IOException {
        Path target = Files.createFile(tempDir.resolve("目标.txt"));
        Path link = tempDir.resolve("链接.txt");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | FileSystemException e) {
            abort("当前环境无法创建符号链接，跳过此用例。" + e.getMessage());
        }

        assertThrows(FileSystemException.class, () -> FileMetadataReader.read(new ScanSource(tempDir), link));
    }
}
