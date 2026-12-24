package org.findme.cli;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.ScanService;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;

/** 第一阶段的离线演示。只允许使用本次创建的临时目录和数据库。 */
final class ScanDemo {
    private ScanDemo() {
    }

    static String run() throws IOException, SQLException, ExecutionException, InterruptedException {
        Path demo = Files.createTempDirectory("findme-demo-");
        Path db = demo.resolve("index.db");
        Path course = demo.resolve("课程资料");
        Path draft = course.resolve("初稿");
        Path report = course.resolve("实验报告.txt");
        Path earlier = draft.resolve("实验报告.txt");
        Path excluded = course.resolve("私人笔记.txt");
        Path downloads = demo.resolve("下载");
        Path readme = downloads.resolve("README");
        try {
            Files.createDirectories(draft);
            Files.createDirectory(downloads);
            for (Path file : List.of(report, earlier, excluded, readme)) {
                Files.createFile(file);
            }
            var source = new ScanSource(course, AccessLevel.METADATA, Map.of(),
                    Set.of(excluded.getFileName()), true);
            try (var service = new ScanService(new ScanRepository(db))) {
                long a = service.saveSource(source);
                long b = service.saveSource(new ScanSource(downloads));
                var first = service.refresh(a);
                var second = service.refresh(b);
                var courses = first.get();
                var other = second.get();

                var reopened = new ScanRepository(db);
                var reports = reopened.files(a);
                int saved = reports.size() + reopened.files(b).size();
                service.revoke(a);
                int revoked = reopened.files(a).size();
                int retained = reopened.files(b).size();
                if (saved != 3 || reports.size() != 2
                        || !reports.stream().allMatch(file -> file.fileName().equals("实验报告.txt"))
                        || courses.skipped() != 1 || !courses.failures().isEmpty()
                        || !other.failures().isEmpty() || revoked != 0 || retained != 1
                        || !Files.exists(report) || !Files.exists(excluded)) {
                    throw new IOException("扫描、保存或撤销结果与样例预期不符");
                }
                return String.format(Locale.ROOT, """
                        {"status":"ok","saved":%d,"skipped":%d,"revokedSourceFiles":%d,"otherSourceFiles":%d}""",
                        saved, courses.skipped(), revoked, retained);
            }
        } finally {
            // 只清理上述固定样例，避免递归删除其他文件。
            for (Path item : List.of(report, earlier, excluded, readme, draft, course, downloads, db, demo)) {
                Files.deleteIfExists(item);
            }
        }
    }
}
