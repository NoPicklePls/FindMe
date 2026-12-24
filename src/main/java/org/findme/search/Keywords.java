package org.findme.search;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** 按空白分词，按字面匹配，用户输入的标点没有查询语法含义。 */
final class Keywords {
    private Keywords() {
    }

    static List<String> split(String query) {
        return Arrays.stream(query.split("(?U)\\s+"))
                .filter(word -> !word.isEmpty())
                .distinct()
                .toList();
    }

    static Pattern literal(String term) {
        return Pattern.compile(term, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
