package org.findme.search;

import org.findme.model.FileMetadata;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** 大小按字节计，含上下限。修改时间含起点，不含终点，null 表示该端不限。 */
public record SearchFilter(Set<String> extensions, long minBytes, long maxBytes,
                           Instant fromInclusive, Instant beforeExclusive) {
    public static final SearchFilter ALL =
            new SearchFilter(Set.of(), 0, Long.MAX_VALUE, null, null);

    /** 最近 N 个本地日历日，含今天（左闭右开区间）。0 表示不限制时间，负数抛出异常。 */
    public static SearchFilter recent(String extension, int days, long minBytes, long maxBytes) {
        if (days < 0) {
            throw new IllegalArgumentException("最近天数不能为负数");
        }
        ZoneId zone = ZoneId.systemDefault();
        var today = LocalDate.now(zone);
        Set<String> types = (extension == null || extension.isEmpty()) ? Set.of() : Set.of(extension);
        return new SearchFilter(types, minBytes, maxBytes,
                days == 0 ? null : today.minusDays(days - 1).atStartOfDay(zone).toInstant(),
                days == 0 ? null : today.plusDays(1).atStartOfDay(zone).toInstant());
    }

    public SearchFilter {
        if (minBytes < 0 || maxBytes < minBytes) {
            throw new IllegalArgumentException("文件大小范围无效");
        }
        if (fromInclusive != null && beforeExclusive != null && !fromInclusive.isBefore(beforeExclusive)) {
            throw new IllegalArgumentException("起始时间必须早于结束时间");
        }
        extensions = extensions.stream()
                .map(String::strip)
                .map(ext -> ext.startsWith(".") ? ext.substring(1) : ext)
                .map(ext -> ext.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 空集合表示全部类型，集合中的空字符串表示无扩展名。 */
    public boolean matches(FileMetadata file) {
        Instant modified = file.lastModifiedTime();
        return (extensions.isEmpty() || extensions.contains(file.extension()))
                && file.sizeBytes() >= minBytes && file.sizeBytes() <= maxBytes
                && (fromInclusive == null || !modified.isBefore(fromInclusive))
                && (beforeExclusive == null || modified.isBefore(beforeExclusive));
    }
}
