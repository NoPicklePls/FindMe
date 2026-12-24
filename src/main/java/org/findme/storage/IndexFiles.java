package org.findme.storage;

import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.store.NIOFSDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;

/** 只清理 SQLite 已经弃用的版本，不递归删除目录。 */
final class IndexFiles {
    private static final Logger LOG = LoggerFactory.getLogger(IndexFiles.class);

    private IndexFiles() {
    }

    static void checkDirectory(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
            throw new IOException("索引路径不是普通目录");
        }
    }

    static void discard(Path path) {
        try {
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            checkDirectory(path);
            // 若仍有写入者，交由它在关闭时再清理。只删 Lucene 已提交的文件和写锁。
            try (var directory = new NIOFSDirectory(path);
                 var lock = directory.obtainLock(IndexWriter.WRITE_LOCK_NAME)) {
                if (DirectoryReader.indexExists(directory)) {
                    var names = new HashSet<String>();
                    for (var commit : DirectoryReader.listCommits(directory)) {
                        names.addAll(commit.getFileNames());
                    }
                    for (String name : names) {
                        directory.deleteFile(name);
                    }
                }
            }
            Files.deleteIfExists(path.resolve(IndexWriter.WRITE_LOCK_NAME));
            Files.deleteIfExists(path);
        } catch (IOException | SecurityException e) {
            LOG.warn("旧索引已失效，磁盘清理未完成 {}", path, e);
        }
    }
}
