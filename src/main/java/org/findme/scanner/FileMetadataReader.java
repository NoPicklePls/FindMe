package org.findme.scanner;

import org.findme.model.FileMetadata;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;

/** 只读取单个文件的属性，不打开正文，也不按扩展名筛选。 */
public final class FileMetadataReader {
    private FileMetadataReader() {
    }

    /**
     * 不跟随文件本身的符号链接。父目录和授权范围由调用方检查。
     * @throws IOException 文件不存在、无法读取属性或目标不是普通文件时抛出
     */
    public static FileMetadata read(Path file) throws IOException {
        Path path = file.toAbsolutePath().normalize();
        return fromAttributes(path, readAttributes(path));
    }

    static BasicFileAttributes readAttributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    // 目录扫描在判断文件类型时已经取得属性，直接复用，避免再次访问文件系统。
    static FileMetadata fromAttributes(Path path, BasicFileAttributes attributes) throws FileSystemException {
        if (!attributes.isRegularFile()) {
            throw new FileSystemException(path.toString(), null, "只支持普通文件");
        }

        String fileName = path.getFileName().toString();
        return new FileMetadata(path, fileName, extensionOf(fileName), attributes.size(),
                attributes.creationTime().toInstant(), attributes.lastModifiedTime().toInstant());
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        // 开头的点（如 .gitignore）和末尾的点都不引出扩展名。
        if (dot <= 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
