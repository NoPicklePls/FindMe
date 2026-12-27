package org.findme.search;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.ScanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class VersionFinderTest {
    private static final String TEXT = "课程实验记录：处理多个文件时，记录每轮完成的数量与耗时，比较不同配置下的性能。";
    @TempDir Path temp;
    private ScanSource source;
    private ScanRepository repository;
    private long id;
    private VersionFinder finder;

    @BeforeEach
    void prepare() throws Exception {
        var folder = Files.createDirectory(temp.resolve("实验"));
        Files.createDirectory(folder.resolve("归档"));
        source = new ScanSource(folder, AccessLevel.CONTENT,
                Map.of(Path.of("归档"), AccessLevel.METADATA), Set.of(), true);
        repository = new ScanRepository(temp.resolve("index.db"));
        id = repository.saveSource(source);
        finder = new VersionFinder(repository, () -> false);
    }

    private FileMetadata write(String name, String text) throws IOException {
        return FileMetadataReader.read(source, Files.writeString(source.root().resolve(name), text));
    }

    private List<FileMetadata> index(FileMetadata... files) throws SQLException {
        var input = List.of(files);
        assertTrue(repository.replaceFiles(id, input));
        return input;
    }

    @Test
    void excludesExactCopiesButKeepsFormattingChangesAndSortsByScore() throws Exception {
        var base = write("初稿.txt", TEXT);
        var copy = write("下载.txt", TEXT);
        var changed = write("修订.TXT", TEXT + "本次共运行五轮。");
        var typography = write("换标点.txt", TEXT.replace("。", "！"));
        var other = write("同主题.txt", "开学第一周的工作安排，购买课程实验用的计时器，确认每间教室的使用时间。");
        var files = index(base, copy, changed, typography, other);
        var report = finder.find(base, files);
        assertEquals(1, report.copies());
        assertEquals(3, report.compared());
        assertEquals(List.of(typography, changed), report.matches().stream().map(VersionFinder.Match::file).toList());
        assertEquals(100, report.matches().getFirst().score());
        assertTrue(report.matches().getLast().score() < 100);
        assertEquals(1, finder.find(base, List.of(base, changed, changed)).compared());
    }

    @Test
    void supportsComparingAcrossTextPdfAndWord() throws Exception {
        String text = "Average latency decreased when the same workers processed every file.";
        var base = write("原文.txt", text);
        var docx = source.root().resolve("整理.docx");
        try (var document = new XWPFDocument(); var output = Files.newOutputStream(docx)) {
            document.createParagraph().createRun().setText(text);
            document.write(output);
        }
        var pdf = source.root().resolve("引用.pdf");
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                stream.newLineAtOffset(55, 700);
                stream.showText(text);
                stream.endText();
            }
            document.save(pdf.toFile());
        }
        var report = finder.find(base, index(base, FileMetadataReader.read(source, docx),
                FileMetadataReader.read(source, pdf)));
        assertEquals(List.of(100, 100), report.matches().stream().map(VersionFinder.Match::score).toList());
        assertEquals(0, report.copies());
    }

    @Test
    void skipsUnapprovedAndUnsupportedFilesAndReportsDamagedOrMissingOnes() throws Exception {
        var base = write("原文.txt", TEXT);
        var denied = write("归档/副本.txt", TEXT);
        var other = write("其他.bin", TEXT);
        var broken = write("错误.docx", "bad");
        var missing = write("消失.txt", TEXT);
        var revised = write("整理.txt", TEXT + "结束");
        var files = index(base, denied, other, broken, missing, revised);
        Files.delete(missing.path());
        Files.delete(denied.path());
        var report = finder.find(base, files);
        assertEquals(List.of(broken, missing), report.failures().stream().map(DuplicateFinder.Failure::file).toList());
        assertEquals(1, report.matches().size());
        assertEquals(0, report.copies());
        assertThrows(IllegalArgumentException.class, () -> finder.find(denied, files));
        assertThrows(IllegalArgumentException.class, () -> finder.find(other, files));
        assertThrows(IllegalArgumentException.class, () -> finder.find(base, List.of(revised)));
    }

    @Test
    void rejectsShortStaleOrRevokedReferenceAndSupportsCancellation() throws Exception {
        var base = write("原文.txt", TEXT);
        var tiny = write("短文.txt", "重复");
        var files = index(base, tiny);
        assertThrows(IllegalArgumentException.class, () -> finder.find(tiny, files));
        assertThrows(CancellationException.class, () -> new VersionFinder(repository, () -> true).find(base, files));
        Files.writeString(base.path(), "已修改");
        assertThrows(IOException.class, () -> finder.find(base, files));
        repository.revoke(id);
        assertThrows(IllegalArgumentException.class, () -> finder.find(base, files));
    }
}
