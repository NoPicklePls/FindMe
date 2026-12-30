package org.findme.search;

import org.findme.model.FileMetadata;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 覆盖文件多条件筛选（扩展名、大小闭区间、修改时间左闭右开区间及非法边界）。 */
class SearchFilterTest {
    private static FileMetadata file(String name, long bytes, Instant modified) {
        return FileMetadata.of(Path.of("D:\\资料", name), bytes, modified, modified);
    }

    @Test
    void normalizesExtensionCaseAndLeadingDot() {
        var filter = new SearchFilter(Set.of(" .PDF ", "TxT"), 0, Long.MAX_VALUE, null, null);
        assertEquals(Set.of("pdf", "txt"), filter.extensions());
        assertTrue(filter.matches(file("报告.pdf", 100, Instant.EPOCH)));
        assertTrue(filter.matches(file("笔记.TXT", 100, Instant.EPOCH)));
        assertFalse(filter.matches(file("表格.docx", 100, Instant.EPOCH)));
    }

    @Test
    void distinguishesAllTypesFromExtensionlessFiles() {
        var extensionless = file("README", 50, Instant.EPOCH);
        var pdf = file("手册.pdf", 50, Instant.EPOCH);

        assertTrue(SearchFilter.ALL.matches(extensionless));
        assertTrue(SearchFilter.ALL.matches(pdf));

        var onlyNoExt = new SearchFilter(Set.of(""), 0, Long.MAX_VALUE, null, null);
        assertTrue(onlyNoExt.matches(extensionless));
        assertFalse(onlyNoExt.matches(pdf));
    }

    @Test
    void enforcesInclusiveByteRangeAndHalfOpenTimeRange() {
        Instant start = Instant.parse("2026-12-20T00:00:00Z");
        Instant end = Instant.parse("2026-12-27T00:00:00Z");
        var filter = new SearchFilter(Set.of(), 1024, 2048, start, end);

        // 大小闭区间：[1024, 2048]
        assertTrue(filter.matches(file("a.txt", 1024, start)));
        assertTrue(filter.matches(file("b.txt", 2048, end.minusMillis(1))));
        assertFalse(filter.matches(file("small.txt", 1023, start)));
        assertFalse(filter.matches(file("large.txt", 2049, start)));

        // 时间左闭右开：[start, end)
        assertFalse(filter.matches(file("too-old.txt", 1500, start.minusMillis(1))));
        assertFalse(filter.matches(file("at-end.txt", 1500, end)));
    }

    @Test
    void recentUsesLocalCalendarDaysIncludingToday() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        Instant todayStart = today.atStartOfDay(zone).toInstant();
        Instant yesterdayLast = todayStart.minusMillis(1);
        Instant sixDaysAgoStart = today.minusDays(6).atStartOfDay(zone).toInstant();
        Instant sevenDaysAgoLast = sixDaysAgoStart.minusMillis(1);
        Instant tomorrowStart = today.plusDays(1).atStartOfDay(zone).toInstant();

        var onlyToday = SearchFilter.recent("pdf", 1, 0, Long.MAX_VALUE);
        assertTrue(onlyToday.matches(file("今日.pdf", 10, todayStart)));
        assertFalse(onlyToday.matches(file("昨日.pdf", 10, yesterdayLast)));
        assertFalse(onlyToday.matches(file("明日.pdf", 10, tomorrowStart)));

        var recent7 = SearchFilter.recent(null, 7, 0, Long.MAX_VALUE);
        assertTrue(recent7.extensions().isEmpty());
        assertTrue(recent7.matches(file("七日边界.txt", 10, sixDaysAgoStart)));
        assertFalse(recent7.matches(file("八天前.txt", 10, sevenDaysAgoLast)));

        var unlimited = SearchFilter.recent("", 0, 0, Long.MAX_VALUE);
        assertNull(unlimited.fromInclusive());
        assertNull(unlimited.beforeExclusive());
    }

    @Test
    void rejectsNegativeDaysAndInvalidRanges() {
        var negativeDays = assertThrows(IllegalArgumentException.class,
                () -> SearchFilter.recent("pdf", -1, 0, Long.MAX_VALUE));
        assertTrue(negativeDays.getMessage().contains("负数"));

        assertThrows(IllegalArgumentException.class,
                () -> new SearchFilter(Set.of(), -1, 100, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new SearchFilter(Set.of(), 200, 100, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new SearchFilter(Set.of(), 0, 100, Instant.EPOCH, Instant.EPOCH));
    }
}
