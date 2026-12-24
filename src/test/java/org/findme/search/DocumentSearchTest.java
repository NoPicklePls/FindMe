package org.findme.search;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.DirectoryScanner;
import org.findme.storage.ScanRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentSearchTest {
    @Test
    void validParagraphsRemainSearchableAfterReopeningDespiteOneCorruptDocx(@TempDir Path temp) throws Exception {
        Path root = Files.createDirectory(temp.resolve("实验资料"));
        Path damaged = Files.writeString(root.resolve("01 损坏.docx"), "损坏样例");
        Path word = root.resolve("02 报告.docx");
        Path pdf = root.resolve("03 报告.pdf");
        writeDocx(word);
        writePdf(pdf);

        Path database = temp.resolve("files.db");
        var repository = new ScanRepository(database);
        var source = new ScanSource(root, AccessLevel.CONTENT, Map.of(), Set.of(), true);
        long id = repository.saveSource(source);
        assertTrue(repository.replaceFiles(id, DirectoryScanner.scan(source).files()));
        var report = new SearchService(repository).rebuild(id);
        assertEquals(1, report.failures().size());
        assertEquals(damaged, report.failures().getFirst().path());

        // 用新仓库和新服务直接查询，不再扫描或重建索引。
        var reopened = new SearchService(new ScanRepository(database));
        var wordHits = reopened.byContent("线程池");
        assertEquals(1, wordHits.size());
        assertEquals(word, wordHits.getFirst().file().path());
        assertEquals(2, wordHits.getFirst().number());
        assertEquals("线程池复用了工作线程。", wordHits.getFirst().text());
        assertEquals("<mark>线程池</mark>复用了工作线程。", wordHits.getFirst().highlightedHtml());

        var pdfHits = reopened.byContent("latency");
        assertEquals(1, pdfHits.size());
        assertEquals(pdf, pdfHits.getFirst().file().path());
        assertEquals(1, pdfHits.getFirst().number());
        assertEquals("Average latency decreased.", pdfHits.getFirst().text());
        assertEquals("Average <mark>latency</mark> decreased.", pdfHits.getFirst().highlightedHtml());
    }

    private static void writeDocx(Path path) throws IOException {
        try (var document = new XWPFDocument(); var output = Files.newOutputStream(path)) {
            document.createParagraph().createRun().setText("实验结果");
            document.createParagraph();
            document.createParagraph().createRun().setText("线程池复用了工作线程。");
            document.write(output);
        }
    }

    private static void writePdf(Path path) throws IOException {
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 700);
                content.showText("Average latency decreased.");
                content.endText();
            }
            document.save(path.toFile());
        }
    }
}
