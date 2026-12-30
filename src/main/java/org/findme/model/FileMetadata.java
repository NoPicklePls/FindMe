package org.findme.model;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;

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
    /** 从磁盘属性或数据库还原时，文件名、扩展名都从路径推导。 */
    public static FileMetadata of(Path path, long sizeBytes, Instant created, Instant modified) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        // 单独的前导点（如 .gitignore）和末尾的点都不引出扩展名。
        String extension = dot <= 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return new FileMetadata(path, name, extension, sizeBytes, created, modified);
    }
}

