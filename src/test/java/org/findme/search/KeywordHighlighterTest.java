package org.findme.search;

import org.findme.search.KeywordHighlighter.Segment;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.findme.search.KeywordHighlighter.highlight;
import static org.findme.search.KeywordHighlighter.segments;
import static org.junit.jupiter.api.Assertions.assertEquals;

class KeywordHighlighterTest {
    @Test
    void returnsPlainTextForDesktopWithoutHtmlEscapes() {
        assertEquals(List.of(new Segment("<", false), new Segment("Java", true),
                        new Segment("> & ", false), new Segment("📄", true)),
                segments("<Java> & 📄", "java 📄"));
    }

    @Test
    void mergesOverlappingAndAdjacentMatchesIntoOneSegment() {
        assertEquals(List.of(new Segment("b", false), new Segment("anana线程池", true),
                        new Segment("！", false)),
                segments("banana线程池！", "ana 线程 程池"));
    }

    @Test
    void skipsEmptySegmentsAndKeepsUnmatchedTextWhole() {
        assertEquals(List.of(), segments("", "java"));
        assertEquals(List.of(new Segment("Java", false)), segments("Java", " \t　"));
        assertEquals(List.of(new Segment("Java", false)), segments("Java", "线程池"));
    }

    @Test
    void preservesOriginalCaseAndMarksEveryOccurrence() {
        assertEquals("<mark>Java</mark> 与 <mark>JAVA</mark> 的<mark>线程池</mark>",
                highlight("Java 与 JAVA 的线程池", "java　线程池 java"));
    }

    @Test
    void mergesOverlapsWithinAndAcrossTerms() {
        assertEquals("b<mark>anana</mark>", highlight("banana", "ana"));
        assertEquals("用<mark>线程池管理</mark>任务", highlight("用线程池管理任务", "池管理 线程池 线程"));
    }

    @Test
    void treatsPunctuationAndEmojiAsLiteralText() {
        assertEquals("😀<mark>[1].*</mark> / <mark>📄</mark>！", highlight("😀[1].* / 📄！", "📄 [1].*"));
    }

    @Test
    void escapesEvenWhenTextInsideTheMatchContainsMarkup() {
        assertEquals("<mark>&lt;script&gt;</mark>&amp;&lt;/script&gt;", highlight("<script>&</script>", "<script>"));
        assertEquals("&amp;", highlight("&", "amp"));
    }

    @Test
    void emptyQueryOnlyEscapesTheOriginalText() {
        assertEquals("&lt;a title=&quot;x&quot;&gt;&#39;&amp;", highlight("<a title=\"x\">'&", ""));
        assertEquals("&lt;mark&gt;", highlight("<mark>", " \t　"));
        assertEquals("", highlight("", "java"));
    }
}
