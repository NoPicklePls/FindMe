package org.findme.search;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentExtractorTest {
    @Test
    void unsupportedExtensionDoesNotConsumeInput() {
        var input = new ByteArrayInputStream(new byte[]{1, 2});
        assertFalse(DocumentExtractor.supports("doc"));
        assertFalse(DocumentExtractor.supports("TXT"));
        assertThrows(IOException.class, () -> DocumentExtractor.extract(input, "doc"));
        assertEquals(2, input.available());
    }

    @Test
    void removesUtf8BomAndBlankLines() throws IOException {
        String text = "\uFEFF  第一段  \r\n \t\r\n第二段\n";
        assertEquals(List.of("第一段", "第二段"), extract(text.getBytes(StandardCharsets.UTF_8), "txt"));
    }

    @Test
    void supportsLegacyChineseTextButRejectsInvalidBytes() throws IOException {
        byte[] legacy = "线程池实验".getBytes(Charset.forName("GB18030"));
        assertEquals(List.of("线程池实验"), extract(legacy, "txt"));
        assertThrows(IOException.class, () -> extract(new byte[]{(byte) 0xFF}, "txt"));
    }

    @Test
    void lengthLimitCountsCharactersBeforeRemovingWhitespace() throws IOException {
        String full = "文".repeat(1_000_000);
        assertEquals(List.of(full), extract(full.getBytes(StandardCharsets.UTF_8), "txt"));
        assertThrows(IOException.class, () -> extract((full + " ").getBytes(StandardCharsets.UTF_8), "txt"));
    }

    @Test
    void extractsSeparateDocxParagraphs() throws IOException {
        var output = new ByteArrayOutputStream();
        try (var document = new XWPFDocument()) {
            document.createParagraph().createRun().setText("Java 实验");
            document.createParagraph();
            document.createParagraph().createRun().setText("线程池测试结果");
            document.write(output);
        }
        assertEquals(List.of("Java 实验", "线程池测试结果"), extract(output.toByteArray(), "docx"));
    }

    @Test
    void readsTextFromPdfWithoutOcr() throws IOException {
        var output = new ByteArrayOutputStream();
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 700);
                content.showText("Thread pool report");
                content.endText();
            }
            document.save(output);
        }
        assertTrue(extract(output.toByteArray(), "pdf").contains("Thread pool report"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pdf", "docx"})
    void reportsDamagedDocument(String extension) {
        byte[] damaged = "invalid document".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> extract(damaged, extension));
    }

    private static List<String> extract(byte[] data, String extension) throws IOException {
        assertTrue(DocumentExtractor.supports(extension));
        return DocumentExtractor.extract(new ByteArrayInputStream(data), extension);
    }
}
