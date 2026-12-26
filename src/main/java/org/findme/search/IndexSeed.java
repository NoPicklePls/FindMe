package org.findme.search;

import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.store.NIOFSDirectory;
import org.findme.storage.ScanRepository.Snapshot;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** 用上一次已提交的 Lucene 文件作为新版本的起点。 */
final class IndexSeed {
    static final Map<String, String> FORMAT = Map.of("findme", "path-key-1");

    private IndexSeed() {}

    static boolean reusable(Snapshot previous) {
        try {
            committedFiles(previous);
            return true;
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            return false;
        }
    }

    private static List<Path> committedFiles(Snapshot previous) throws IOException {
        previous.checkDirectory();
        Path root = previous.directory();
        // 在 Lucene 打开文件前拒绝目录联接和链接，复制时也只接受当前目录的普通文件。
        try (var entries = Files.newDirectoryStream(root)) {
            for (Path path : entries) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("索引目录含非普通文件");
                }
            }
        }
        try (var directory = new NIOFSDirectory(root); var reader = DirectoryReader.open(directory)) {
            var commit = reader.getIndexCommit();
            if (!FORMAT.equals(commit.getUserData())) {
                throw new IOException("正文索引需要升级");
            }
            var files = new ArrayList<Path>();
            for (String name : commit.getFileNames()) {
                Path file = root.resolve(name);
                if (!root.equals(file.getParent()) || !name.equals(file.getFileName().toString())
                        || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("索引文件无效");
                }
                files.add(file);
            }
            return files;
        }
    }

    static void copy(Snapshot previous, Path target) throws IOException {
        var copied = new ArrayList<Path>();
        try {
            for (Path file : committedFiles(previous)) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new CancellationException("索引任务已取消");
                }
                Path output = target.resolve(file.getFileName());
                try {
                    // Lucene 提交的文件不可变，后续新增段落和删除标记会生成新的文件。
                    Files.createLink(output, file);
                } catch (IOException | UnsupportedOperationException e) {
                    Files.copy(file, output, LinkOption.NOFOLLOW_LINKS);
                }
                copied.add(output);
                if (!Files.isRegularFile(output, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("无法复用索引文件");
                }
            }
        } catch (IOException | RuntimeException e) {
            // 半途终止的复制还没有完整的提交清单，只清理本次已创建的文件。
            for (Path file : copied) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ex) {
                    e.addSuppressed(ex);
                }
            }
            throw e;
        }
    }
}
