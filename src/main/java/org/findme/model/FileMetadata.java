package org.findme.model;

import java.nio.file.Path;
import java.time.Instant;

/**
 * 普通文件在读取时的基本信息。保留绝对路径和原始文件名，大小以字节为单位。
 * 扩展名不含点，统一为小写，无扩展名时用空字符串。
 */
public record FileMetadata(
        Path path,
        String fileName,
        String extension,
        long sizeBytes,
        Instant creationTime,
        Instant lastModifiedTime
) {
}
