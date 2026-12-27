package org.findme.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionSimilarityTest {
    private static final List<String> DRAFT = List.of(
            "本次实验比较线程池与手动创建线程在并发执行文件扫描任务时的总耗时。");

    @Test
    void findsSmallEditsAndAdditionsWithoutChangingTheReference() {
        var draft = new VersionSimilarity(DRAFT);
        var revised = List.of("本次实验比较线程池与手动创建线程在并发执行文档扫描任务时的总耗时。", "结果见下表。");
        int score = draft.score(revised);
        assertTrue(score >= VersionSimilarity.THRESHOLD && score < 100);
        assertEquals(score, new VersionSimilarity(revised).score(DRAFT));
        assertEquals(0, draft.score(List.of("本文记录了南方不同月份的平均降水量以及气温变化趋势。")));
        assertEquals(100, draft.score(DRAFT));
    }

    @Test
    void ignoresCasePunctuationAndParagraphWrappingButKeepsNumbers() {
        var report = new VersionSimilarity(List.of("Java 实验一：使用 4 个工作线程，处理 30 份文档并统计耗时。"));
        assertEquals(100, report.score(List.of("JAVA实验一使用4个工作", "线程\t处理30份文档并统计耗时")));
        assertTrue(report.score(List.of("Java实验一使用8个工作线程处理30份文档并统计耗时")) < 100);
    }

    @Test
    void requiresEnoughLettersAndDistinctFragmentsOnBothSides() {
        for (var input : List.of(List.<String>of(), List.of("实验报告" + "。".repeat(30)),
                List.of("abc".repeat(1_000)), List.of("abcdefghijklmnopqrs"))) {
            var shortReport = new VersionSimilarity(input);
            assertFalse(shortReport.sufficient());
            assertEquals(0, shortReport.score(DRAFT));
            assertEquals(0, new VersionSimilarity(DRAFT).score(input));
        }
    }

    @Test
    void countsSupplementaryLettersAsSingleCharacters() {
        assertFalse(new VersionSimilarity(List.of("abcdefghijklmnopqr𠀀")).sufficient());
        var comparison = new VersionSimilarity(List.of("abcdefghijklmnopqrs𠀀"));
        assertTrue(comparison.sufficient());
        assertEquals(100, comparison.score(List.of("abcdefghijklmnopqrs𠀀")));
        assertTrue(comparison.score(List.of("abcdefghijklmnopqrs𠀁")) < 100);
    }

    @Test
    void thresholdIncludesFourteenCommonFragmentsOutOfTwenty() {
        var comparison = new VersionSimilarity(List.of("abcdefghijklmnopqrstuv"));
        // 改动两个相隔较远的字符，各影响三个片段。
        assertEquals(VersionSimilarity.THRESHOLD, comparison.score(List.of("abc0efghijk1mnopqrstuv")));
        assertTrue(comparison.score(List.of("abc0efghijk1mnop2rstuv")) < VersionSimilarity.THRESHOLD);
    }

    @Test
    void countsRepeatedFragmentsAtMostAsOftenAsInTheShorterText() {
        String text = "abcdefghijklmnopqrst";
        var comparison = new VersionSimilarity(List.of(text));
        // 18 个片段对 38 个片段，重合 18 个，得分为 36 / 56 × 100 向下取整。
        assertEquals(64, comparison.score(List.of(text, text)));
    }
}
