package org.findme.search;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.DocumentSelector;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.EmptyParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.microsoft.ooxml.OOXMLParser;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.sax.BodyContentHandler;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 只处理调用方已获授权的输入流。调用方负责关闭流。 */
final class DocumentExtractor {
    private static final int MAX_CHARS = 1_000_000;
    private static final String DOCX_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private DocumentExtractor() {
    }

    static boolean supports(String extension) {
        return "txt".equals(extension) || "pdf".equals(extension) || "docx".equals(extension);
    }

    static List<String> extract(InputStream input, String extension) throws IOException {
        if (!supports(extension)) {
            throw new IOException("不支持该正文格式");
        }
        String text = extension.equals("txt") ? readText(input) : parseDocument(input, extension);
        if (text.length() > MAX_CHARS) {
            throw new IOException("正文超过 100 万字符");
        }
        return text.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
    }

    private static String readText(InputStream input) throws IOException {
        // 两种编码每个字符最多占 4 字节。预留 BOM，再多读 1 字节判断是否超限。
        byte[] bytes = input.readNBytes(MAX_CHARS * 4 + 4);
        if (bytes.length == MAX_CHARS * 4 + 4) {
            throw new IOException("正文超过 100 万字符");
        }
        boolean bom = bytes.length >= 3 && bytes[0] == (byte) 0xEF
                && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF;
        int start = bom ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(bytes, start, bytes.length - start)).toString();
        } catch (CharacterCodingException e) {
            if (bom) {
                throw new IOException("带 BOM 的 UTF-8 文本编码错误", e);
            }
            return Charset.forName("GB18030").newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }

    private static String parseDocument(InputStream input, String extension) throws IOException {
        // 只提取主文档。禁止递归解析附件，不为文档中的外部引用提供加载器。
        ParseContext context = new ParseContext();
        context.set(Parser.class, EmptyParser.INSTANCE);
        context.set(DocumentSelector.class, metadata -> false);
        BodyContentHandler body = new BodyContentHandler(MAX_CHARS);
        Metadata metadata = new Metadata();
        try {
            if (extension.equals("pdf")) {
                PDFParser parser = new PDFParser();
                parser.getPDFParserConfig().setOcrStrategy(PDFParserConfig.OCR_STRATEGY.NO_OCR);
                parser.setExtractInlineImages(false);
                parser.setExtractActions(false);
                parser.parse(input, body, metadata, context);
            } else {
                OOXMLParser parser = new OOXMLParser();
                parser.setExtractMacros(false);
                parser.setIncludeDeletedContent(false);
                parser.parse(input, body, metadata, context);
                if (!DOCX_TYPE.equals(metadata.get(Metadata.CONTENT_TYPE))) {
                    throw new IOException("文件内容与 DOCX 格式不符");
                }
            }
        } catch (SAXException | TikaException | RuntimeException e) {
            throw new IOException("无法解析 " + extension + " 正文", e);
        }
        return body.toString();
    }
}
