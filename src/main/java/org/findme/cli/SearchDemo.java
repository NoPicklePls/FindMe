package org.findme.cli;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.ScanService;
import org.findme.search.ParagraphHit;
import org.findme.search.SearchFilter;
import org.findme.search.SearchService;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ExecutionException;

/** 关键词只用于查询本次创建的三份同名样例，不接受用户目录。 */
final class SearchDemo {
    private SearchDemo() {
    }

    static String run(String keywords) throws IOException, SQLException, ExecutionException, InterruptedException {
        Path demo = Files.createTempDirectory("findme-search-");
        Path db = demo.resolve("index.db");
        Path root = demo.resolve("课程资料");
        Path draft = root.resolve("初稿");
        Path latest = root.resolve("定稿");
        Path a = draft.resolve("实验报告.txt");
        Path b = latest.resolve("实验报告.txt");
        Path onlyName = root.resolve("实验报告.txt");
        try {
            Files.createDirectories(draft);
            Files.createDirectory(latest);
            Files.writeString(a, "计划比较线程池和手动创建线程的开销。");
            Files.writeString(b, "Java 并发实验\n\n线程池复用了工作线程，减少了创建开销。");
            Files.writeString(onlyName, "线程池资料，仅授权文件属性。");
            Files.setLastModifiedTime(a, FileTime.fromMillis(1000));
            Files.setLastModifiedTime(b, FileTime.fromMillis(2000));
            var source = new ScanSource(root, AccessLevel.METADATA,
                    Map.of(draft.getFileName(), AccessLevel.CONTENT, latest.getFileName(), AccessLevel.CONTENT),
                    Set.of(), true);
            var repository = new ScanRepository(db);
            try (var scanner = new ScanService(repository)) {
                long id = scanner.saveSource(source);
                try {
                    scanner.refresh(id).get();
                    var report = new SearchService(repository).rebuild(id);
                    var search = new SearchService(new ScanRepository(db));
                    var filter = new SearchFilter(Set.of("txt"), 1, 1024, null, null);
                    int names = search.byName("实验报告", filter).size();
                    if (names != 3 || report.indexed() != 2 || report.skipped() != 1 || !report.failures().isEmpty()) {
                        throw new IOException("演示样例的授权或索引结果与预期不符");
                    }
                    var hits = search.byContent(keywords, "实验报告", filter);
                    return summary(root, names, report.indexed(), hits);
                } finally {
                    scanner.revoke(id);
                }
            }
        } finally {
            for (Path item : List.of(a, b, onlyName, draft, latest, root, db, demo)) {
                Files.deleteIfExists(item);
            }
        }
    }

    // 仅输出固定样例的相对路径和已转义的单行内容，不拼接用户输入。
    private static String summary(Path root, int names, int indexed, List<ParagraphHit> hits) {
        var rows = new StringJoiner(",", "[", "]");
        for (var hit : hits) {
            String path = root.relativize(hit.file().path()).toString().replace('\\', '/');
            rows.add("{\"path\":\"" + path + "\",\"number\":" + hit.number()
                    + ",\"html\":\"" + hit.highlightedHtml() + "\"}");
        }
        return "{\"status\":\"ok\",\"byName\":" + names + ",\"indexed\":" + indexed + ",\"hits\":" + rows + "}";
    }
}
