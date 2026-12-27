package org.findme.cli;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.ScanService;
import org.findme.search.DuplicateFinder;
import org.findme.search.VersionFinder;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;

/** 仅使用临时样例，验证查重、版本提示与工作区关联。 */
final class OrganizeDemo {
    private OrganizeDemo() {}

    static String run() throws IOException, SQLException, ExecutionException, InterruptedException {
        Path demo = Files.createTempDirectory("findme-organize-");
        Path db = demo.resolve("index.db");
        Path root = demo.resolve("课程资料");
        Path shared = root.resolve("可读正文");
        Path original = shared.resolve("初稿.txt");
        Path copy = shared.resolve("副本.txt");
        Path revised = shared.resolve("修订稿.txt");
        Path metadata = root.resolve("仅文件信息.txt");
        try {
            Files.createDirectories(shared);
            String draft = "本次实验比较线程池与手动创建线程在并发执行文件扫描任务时的总耗时。";
            String revision = draft + "每组运行五次。";
            Files.writeString(original, draft);
            Files.writeString(copy, draft);
            Files.writeString(revised, revision);
            // 这份内容与初稿相同，但授权不足，不应出现在查重结果中。
            Files.writeString(metadata, draft);
            var source = new ScanSource(root, AccessLevel.METADATA,
                    Map.of(shared.getFileName(), AccessLevel.CONTENT), Set.of(), true);
            var repository = new ScanRepository(db);
            try (var scanner = new ScanService(repository)) {
                long id = scanner.saveSource(source);
                var scan = scanner.refresh(id).get();
                var files = scanner.files(id);
                if (files.size() != 4 || !scan.failures().isEmpty()) throw new IOException("演示样例扫描失败");
                var reference = files.stream().filter(file -> file.path().equals(original)).findFirst()
                        .orElseThrow(() -> new IOException("缺少初稿"));
                var duplicates = new DuplicateFinder(repository, () -> false).find(files);
                var versions = new VersionFinder(repository, () -> false).find(reference, files);
                int metadataOnly = files.size() - duplicates.eligible();
                var copies = duplicates.groups().stream().flatMap(List::stream).map(file -> file.path()).toList();
                if (metadataOnly != 1 || !duplicates.failures().isEmpty() || duplicates.groups().size() != 1
                        || copies.size() != 2 || !copies.containsAll(List.of(original, copy))
                        || !versions.failures().isEmpty() || versions.copies() != 1
                        || versions.compared() != 1 || versions.matches().size() != 1
                        || !versions.matches().getFirst().file().path().equals(revised)) {
                    throw new IOException("副本或相似版本与样例预期不符");
                }

                var spaces = new WorkspaceStore(repository);
                var selected = versions.matches().getFirst().file();
                long workspace = spaces.create("Java 实验").id();
                spaces.add(workspace, selected);
                var reopened = new WorkspaceStore(new ScanRepository(db));
                var saved = reopened.files(workspace);
                reopened.remove(workspace, selected);
                int remaining = reopened.files(workspace).size();
                boolean intact = Files.readString(revised).equals(revision);
                if (!saved.equals(List.of(selected)) || remaining != 0 || !intact) {
                    throw new IOException("工作区关联或原文件与样例预期不符");
                }
                return String.format(Locale.ROOT, """
                        {"status":"ok","metadataOnly":%d,"duplicateGroups":%d,"duplicateFiles":%d,"similarVersions":%d,"savedLinks":%d,"remainingLinks":%d,"originalIntact":%b}""",
                        metadataOnly, duplicates.groups().size(), copies.size(),
                        versions.matches().size(), saved.size(), remaining, intact);
            }
        } catch (IllegalArgumentException | CancellationException e) {
            throw new IOException("整理演示未完成", e);
        } finally {
            for (Path item : List.of(original, copy, revised, metadata, shared, root, db, demo)) {
                Files.deleteIfExists(item);
            }
        }
    }
}
