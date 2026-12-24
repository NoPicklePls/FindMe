package org.findme.search;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;

/** 只接受本次扫描得到的记录。授权和文件状态均符合时才交给解析器。 */
final class ContentReader {
    private static final int MAX_BYTES = 16 * 1024 * 1024;

    private ContentReader() {
    }

    static boolean canRead(ScanSource source, FileMetadata file) {
        return AccessPolicy.forFile(source, file.path()) == AccessLevel.CONTENT
                && DocumentExtractor.supports(file.extension());
    }

    static List<String> read(ScanSource source, FileMetadata file) throws IOException {
        if (!canRead(source, file)) {
            throw new AccessDeniedException(file.path().toString());
        }
        if (file.sizeBytes() > MAX_BYTES) {
            throw new IOException("文件超过 16 MiB");
        }
        checkUnchanged(source, file);
        byte[] data;
        try (var input = Files.newInputStream(file.path(), LinkOption.NOFOLLOW_LINKS)) {
            // 多读一个字节即可判断文件是否变长，避免无限读取增长中的文件。
            data = input.readNBytes((int) file.sizeBytes() + 1);
        }
        if (data.length != file.sizeBytes()) {
            throw new IOException("文件长度已变，请重新扫描");
        }
        List<String> paragraphs = DocumentExtractor.extract(new ByteArrayInputStream(data), file.extension());
        checkUnchanged(source, file);
        return paragraphs;
    }

    static void checkUnchanged(ScanSource source, FileMetadata file) throws IOException {
        if (!FileMetadataReader.read(source, file.path()).equals(file)) {
            throw new IOException("文件信息已变，请重新扫描");
        }
    }
}
