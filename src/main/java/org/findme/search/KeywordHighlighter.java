package org.findme.search;

import java.util.Arrays;

/** 先在原文中定位命中，再输出只含可信 mark 标签的 HTML 片段。 */
final class KeywordHighlighter {
    private KeywordHighlighter() {
    }

    static String highlight(String text, String query) {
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

        StringBuilder html = new StringBuilder();
        boolean inside = false;
        for (int i = 0; i < text.length(); i++) {
            if (marked[i] != inside) {
                inside = marked[i];
                html.append(inside ? "<mark>" : "</mark>");
            }
            switch (text.charAt(i)) {
                case '&' -> html.append("&amp;");
                case '<' -> html.append("&lt;");
                case '>' -> html.append("&gt;");
                case '"' -> html.append("&quot;");
                case '\'' -> html.append("&#39;");
                default -> html.append(text.charAt(i));
            }
        }
        if (inside) {
            html.append("</mark>");
        }
        return html.toString();
    }
}
