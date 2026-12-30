package org.findme.search;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 桌面和命令行共用命中范围，只有输出 HTML 时才转义。 */
public final class KeywordHighlighter {
    public record Segment(String text, boolean highlighted) {
    }

    private KeywordHighlighter() {
    }

    /** 按原文顺序分段，相邻或交叠的命中合并。空原文返回空列表。 */
    public static List<Segment> segments(String text, String query) {
        // 用与原文等长的布尔数组记录命中位置，后续合并相邻与交叠片段。
        boolean[] marked = new boolean[text.length()];
        for (String term : Keywords.split(query)) {
            var matcher = Keywords.literal(term).matcher(text);
            int from = 0;
            while (matcher.find(from)) {
                Arrays.fill(marked, matcher.start(), matcher.end(), true);
                // 只从命中起点前进一个字符，保留 banana 中两个交叠的 ana。
                from = text.offsetByCodePoints(matcher.start(), 1);
            }
        }

        // 连续相同标记合并为一个 Segment，供桌面端 TextFlow 与 CLI HTML 共用。
        var result = new ArrayList<Segment>();
        int start = 0;
        while (start < text.length()) {
            int end = start + 1;
            while (end < text.length() && marked[end] == marked[start]) {
                end++;
            }
            result.add(new Segment(text.substring(start, end), marked[start]));
            start = end;
        }
        return List.copyOf(result);
    }

    static String highlight(String text, String query) {
        StringBuilder html = new StringBuilder();
        for (Segment segment : segments(text, query)) {
            if (segment.highlighted()) {
                html.append("<mark>");
            }
            appendEscaped(html, segment.text());
            if (segment.highlighted()) {
                html.append("</mark>");
            }
        }
        return html.toString();
    }

    private static void appendEscaped(StringBuilder html, String text) {
        for (int i = 0; i < text.length(); i++) {
            switch (text.charAt(i)) {
                case '&' -> html.append("&amp;");
                case '<' -> html.append("&lt;");
                case '>' -> html.append("&gt;");
                case '"' -> html.append("&quot;");
                case '\'' -> html.append("&#39;");
                default -> html.append(text.charAt(i));
            }
        }
    }
}
