package org.findme.search;

import org.findme.model.FileMetadata;

/** 段号从 1 开始，指提取结果中的第几个非空段。 */
public record ParagraphHit(FileMetadata file, int number, String text) {
}
