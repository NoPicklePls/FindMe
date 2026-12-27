package org.findme.search;

import java.util.Arrays;
import java.util.List;

/** 按正文中连续三个字的重合程度提示相似版本。同一基准可反复与多份候选文档比较。 */
public final class VersionSimilarity {
    public static final int THRESHOLD = 70;
    public static final int MIN_CHARACTERS = 20;
    private static final int MIN_DISTINCT = 12;
    private final long[] reference;

    public VersionSimilarity(List<String> paragraphs) {
        reference = fragments(paragraphs);
    }

    public boolean sufficient() {
        return reference.length > 0;
    }

    /** Dice 系数。相同片段按两边出现次数的较小值计数，100 分也不能证明字节完全相同。 */
    public int score(List<String> paragraphs) {
        if (!sufficient()) return 0;
        long[] other = fragments(paragraphs);
        if (other.length == 0) return 0;

        int common = 0;
        int i = 0;
        int j = 0;
        while (i < reference.length && j < other.length) {
            if (reference[i] < other[j]) {
                i++;
            } else if (reference[i] > other[j]) {
                j++;
            } else {
                common++;
                i++;
                j++;
            }
        }
        return (int) (200L * common / (reference.length + other.length));
    }

    private static long[] fragments(List<String> paragraphs) {
        // 按 UTF-16 长度预留上限。跨段接续，避免换行或分页影响结果。
        long[] values = new long[paragraphs.stream().mapToInt(String::length).sum()];
        int first = 0;
        int second = 0;
        int letters = 0;
        for (String line : paragraphs) {
            for (int offset = 0; offset < line.length(); ) {
                int code = line.codePointAt(offset);
                offset += Character.charCount(code);
                if (!Character.isLetterOrDigit(code)) continue;
                code = Character.toLowerCase(code);
                // 每个 Unicode 码点占 21 位，三个码点可无损放进一个 long。
                if (letters >= 2) {
                    values[letters - 2] = ((long) first << 42) | ((long) second << 21) | code;
                }
                first = second;
                second = code;
                letters++;
            }
        }
        if (letters < MIN_CHARACTERS) return new long[0];
        int count = letters - 2;
        Arrays.sort(values, 0, count);
        // 过滤很长却只有几个片段反复出现的文本，如分隔线或页码占位符。
        int distinct = 1;
        for (int i = 1; i < count && distinct < MIN_DISTINCT; i++) {
            if (values[i] != values[i - 1]) distinct++;
        }
        return distinct < MIN_DISTINCT ? new long[0] : Arrays.copyOf(values, count);
    }
}
