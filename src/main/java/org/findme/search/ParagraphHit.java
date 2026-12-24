package org.findme.search;

import org.findme.model.FileMetadata;

/** 段号从 1 开始，指提取结果中的第几个非空段。 */
public record ParagraphHit(FileMetadata file, int number, String text, String query) {
    /** 原文保留给纯文本界面，仅在需要预览时生成带 mark 标签的安全片段。 */
    public String highlightedHtml() {
        return KeywordHighlighter.highlight(text, query);
    }
}
