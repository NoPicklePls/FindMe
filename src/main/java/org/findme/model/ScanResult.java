package org.findme.model;

import java.nio.file.Path;
import java.util.List;

/** 一次扫描的结果。主动跳过的链接和特殊文件与读取失败的条目分开记录。 */
public record ScanResult(List<FileMetadata> files, List<Path> skipped, List<Failure> failures) {
    public ScanResult {
        files = List.copyOf(files);
        skipped = List.copyOf(skipped);
        failures = List.copyOf(failures);
    }

    public record Failure(Path path, String reason) {
    }
}
