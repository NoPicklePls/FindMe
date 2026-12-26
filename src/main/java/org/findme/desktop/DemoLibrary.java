package org.findme.desktop;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;

/** 一个桌面会话只索引自己生成的课程样例，不接收外部目录。 */
final class DemoLibrary implements AutoCloseable {
    enum Scope { CONTENT, NAME, ALL }

    record Result(FileMetadata file, String folder, List<ParagraphHit> hits) {
        Result {
            hits = List.copyOf(hits);
        }
    }

    private final List<Path> created = new ArrayList<>();
    private final Path root;
    private final Path database;
    private ScanRepository repository;
    private long sourceId;

    private DemoLibrary() throws IOException {
        Path temp = Files.createTempDirectory("findme-desktop-");
        created.add(temp);
        root = temp.resolve("样例");
        database = temp.resolve("index.db");
        created.add(database);
    }

    static DemoLibrary open() throws IOException, SQLException, ExecutionException, InterruptedException {
        var library = new DemoLibrary();
        try {
            library.writeSamples();
            library.buildIndex();
            return library;
        } catch (Exception | Error failure) {
            try {
                library.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void buildIndex() throws IOException, SQLException, ExecutionException, InterruptedException {
        var source = new ScanSource(root, AccessLevel.CONTENT,
                Map.of(Path.of("课程资料", "归档"), AccessLevel.METADATA), Set.of(), true);
        repository = new ScanRepository(database);
        try (var scanner = new ScanService(repository)) {
            sourceId = scanner.saveSource(source);
            var scan = scanner.refresh(sourceId).get();
            var index = new SearchService(repository).rebuild(sourceId);
            if (!scan.failures().isEmpty() || !index.failures().isEmpty() || index.skipped() != 1) {
                throw new IOException("桌面样例扫描或正文索引不完整");
            }
        }
    }

    List<Result> search(String text, Scope scope, SearchFilter filter, String location)
            throws IOException, SQLException {
        var search = new SearchService(repository);
        // 文件记录包含完整路径。同名副本分开，文件名和多个段落同时命中也只占一行。
        var grouped = new HashMap<FileMetadata, List<ParagraphHit>>();
        if (text.isBlank() || scope != Scope.CONTENT) {
            for (var file : search.byName(text, filter)) {
                grouped.put(file, new ArrayList<>());
            }
        }
        if (!text.isBlank() && scope != Scope.NAME) {
            for (var hit : search.byContent(text, "", filter)) {
                grouped.computeIfAbsent(hit.file(), key -> new ArrayList<>()).add(hit);
            }
        }

        var results = new ArrayList<Result>();
        grouped.forEach((file, hits) -> {
            Path folder = root.relativize(file.path().getParent());
            if (location.isEmpty() || location.equals(folder.getName(0).toString())) {
                results.add(new Result(file, folder.toString().replace('\\', '/'), hits));
            }
        });
        results.sort(Comparator.comparing((Result row) -> row.file().lastModifiedTime()).reversed()
                .thenComparing(row -> row.file().path()));
        return List.copyOf(results);
    }

    private void writeSamples() throws IOException {
        for (String folder : List.of("", "课程资料", "课程资料/定稿", "课程资料/初稿", "课程资料/归档",
                "我的笔记", "参考文献")) {
            created.add(Files.createDirectory(root.resolve(folder)));
        }
        Path report = sample("课程资料/Java 并发编程实验.docx");
        try (var document = new XWPFDocument(); var output = Files.newOutputStream(report)) {
            for (String line : List.of(
                    "实验三　批量处理文档",
                    "在同一台电脑上，分别用单线程和固定大小的线程池提取 30 份文档的正文，记录每轮耗时。",
                    "每种配置先预热一次，再运行五次，取中位数作为本轮结果。",
                    "当线程池里有四个工作线程时，总耗时最低。增加到八个后，磁盘读取开始排队。",
                    "下一步将文档按大小分组，比较不同负载下线程池的表现。")) {
                document.createParagraph().createRun().setText(line);
            }
            document.write(output);
        }
        writeText("课程资料/定稿/实验报告.txt", 3,
                "Java 并发实验\n线程池复用了工作线程，减少了创建开销。");
        writeText("我的笔记/线程池学习笔记.txt", 28,
                "线程池的队列满了怎么办？\n先看最大线程数，再看拒绝策略。\n关闭线程池前要先停止提交新任务。");
        writeText("课程资料/初稿/实验报告.txt", 96,
                "计划比较线程池和手动创建线程的开销。");
        writeText("参考文献/并发工具阅读摘录.txt", 240,
                "固定大小的线程池限制了同时执行的任务数。队列长度决定了能够等待的任务数。");
        Path guide = sample("参考文献/Java Executor Guide.pdf");
        writePdf(guide);
        Files.setLastModifiedTime(guide, FileTime.from(Instant.now().minus(16, ChronoUnit.DAYS)));
        writeText("课程资料/归档/实验报告.txt", 480,
                "线程池资料，仅授权文件属性。");
    }

    private Path sample(String name) throws IOException {
        Path file = Files.createFile(root.resolve(name));
        created.add(file);
        return file;
    }

    private void writeText(String name, int hoursAgo, String text) throws IOException {
        Path file = Files.writeString(sample(name), text);
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(hoursAgo, ChronoUnit.HOURS)));
    }

    private static void writePdf(Path path) throws IOException {
        // 使用 PDFBox 自带字体，不依赖电脑上安装的字体。
        try (var document = new PDDocument();
             var font = PDDocument.class.getResourceAsStream("/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(PDType0Font.load(document, font), 12);
                content.newLineAtOffset(72, 700);
                content.showText("A Java executor can schedule tasks on a fixed thread pool.");
                content.endText();
            }
            document.save(path.toFile());
        }
    }

    @Override
    public void close() throws IOException {
        // 仓库负责清理 Lucene。只按创建顺序逆序删除自己的文件和空目录。
        if (sourceId != 0) {
            try {
                repository.revoke(sourceId);
                sourceId = 0;
            } catch (SQLException e) {
                throw new IOException("无法移除桌面样例索引", e);
            }
        }
        for (Path path : created.reversed()) {
            Files.deleteIfExists(path);
        }
        created.clear();
    }
}
