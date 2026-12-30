package org.findme.desktop;

import org.findme.model.FileMetadata;
import org.findme.search.ParagraphHit;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 验证搜索结果详情中的文件大小属性格式化与段落高亮安全输出。 */
class SearchResultFormatTest {
    @Test
    void formatsFileSizesAcrossByteToGigabyteBoundaries() {
        assertEquals("0 B", SearchResults.size(0));
        assertEquals("1023 B", SearchResults.size(1023));
        assertEquals("1.0 KB", SearchResults.size(1024));
        assertEquals("1.5 KB", SearchResults.size(1536));
        assertEquals("1.0 MB", SearchResults.size(1024L * 1024));
        assertEquals("1.0 GB", SearchResults.size(1024L * 1024 * 1024));
    }

    @Test
    void paragraphHitEscapesHtmlAndHighlightsMultipleTerms() {
        var file = FileMetadata.of(Path.of("D:\\资料\\报告.txt"), 128, Instant.EPOCH, Instant.EPOCH);
        var hit = new ParagraphHit(file, 2, "使用 <List> 管理 Java 线程池与线程复用", "java 线程");
        assertEquals("使用 &lt;List&gt; 管理 <mark>Java</mark> <mark>线程</mark>池与<mark>线程</mark>复用",
                hit.highlightedHtml());
    }
}
