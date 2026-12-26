package org.findme.desktop;

import org.findme.search.ParagraphHit;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnippetPaneTest {
    @Test
    void keepsSmallDocumentsIntactAndLimitsEachGroupToEightHits() {
        var hit = new ParagraphHit(null, 1, "Java 线程池", "线程池");
        assertSame(hit.text(), SnippetPane.excerpt(hit.text(), hit.query()).text());
        assertEquals(List.of(hit), SnippetPane.page(List.of(hit), 0));
        var hits = Collections.nCopies(50_003, hit);
        assertEquals(8, SnippetPane.page(hits, 0).size());
        assertEquals(8, SnippetPane.page(hits, 6249).size());
        assertEquals(3, SnippetPane.page(hits, 6250).size());
    }

    @Test
    void findsEarliestLiteralMatchRegardlessOfWordOrderAndCase() {
        String text = "前".repeat(998_000) + "JaVa.*" + "后".repeat(1000) + "并发";
        var excerpt = SnippetPane.excerpt(text, "并发　JAVA.*");
        assertTrue(excerpt.before());
        assertTrue(excerpt.after());
        assertTrue(excerpt.text().contains("JaVa.*"));
        assertFalse(excerpt.text().contains("并发"));
        assertTrue(excerpt.text().length() <= 400);
        assertTrue(SnippetPane.excerpt(text, "并发").text().endsWith("并发"));
    }

    @Test
    void neverSplitsSurrogatePairsAtEitherEdgeOrWithinTheFirstMatch() {
        String text = "a".repeat(200) + "🎉" + "b".repeat(99) + "中" + "🎉".repeat(400);
        String excerpt = SnippetPane.excerpt(text, "中").text();
        assertTrue(excerpt.startsWith("🎉"));
        assertTrue(excerpt.endsWith("🎉"));
        assertFalse(excerpt.codePoints().anyMatch(cp -> cp >= 0xD800 && cp <= 0xDFFF));
        String keyword = "📖".repeat(256);
        assertTrue(SnippetPane.excerpt(text + keyword, keyword).text().endsWith(keyword));
    }
}
