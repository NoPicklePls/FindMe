package org.findme.search;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ContentReaderTest {
    @TempDir Path root;

    @Test
    void onlyReadsExplicitlyAllowedDocuments() throws IOException {
        Path folder = Files.createDirectory(root.resolve("公开"));
        var source = new ScanSource(root, AccessLevel.METADATA, Map.of(Path.of("公开"), AccessLevel.CONTENT),
                Set.of(Path.of("公开", "日记.txt")), true);
        Path ok = Files.writeString(folder.resolve("报告.TXT"), "线程池\n实验结果");
        assertEquals(List.of("线程池", "实验结果"), ContentReader.read(source, FileMetadataReader.read(source, ok)));

        // 这些路径根本不存在，仍应先因权限或类型被拒绝。
        for (Path denied : List.of(root.resolve("未授权.txt"), folder.resolve("日记.txt"),
                folder.resolve("视频.mp4"), root.resolveSibling("外部.txt"))) {
            var file = FileMetadata.of(denied, 0, Instant.EPOCH, Instant.EPOCH);
            assertThrows(AccessDeniedException.class, () -> ContentReader.read(source, file));
        }
    }

    @Test
    void rejectsChangesAfterScanAndOversizedFiles() throws IOException {
        var source = new ScanSource(root, AccessLevel.CONTENT, Map.of(), Set.of(), true);
        Path path = Files.writeString(root.resolve("报告.txt"), "原文");
        var saved = FileMetadataReader.read(source, path);
        Files.writeString(path, "替换后的文本");
        assertThrows(IOException.class, () -> ContentReader.read(source, saved));
        var huge = FileMetadata.of(path, 16 * 1024 * 1024 + 1, Instant.EPOCH, Instant.EPOCH);
        assertEquals("文件超过 16 MiB", assertThrows(IOException.class, () -> ContentReader.read(source, huge)).getMessage());
    }
}
