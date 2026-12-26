package org.findme.desktop;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import org.findme.search.KeywordHighlighter;
import org.findme.search.ParagraphHit;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** 只为当前组创建控件，长段落只高亮命中附近的摘录。 */
final class SnippetPane extends VBox {
    private static final int PAGE_SIZE = 8;
    private static final int WINDOW = 400;
    private final List<ParagraphHit> hits;
    private final VBox rows = new VBox(13);
    private final Button previous = new Button("上一组");
    private final Button next = new Button("下一组");
    private final Label position = label("", "secondary");
    private int current;

    record Excerpt(String text, boolean before, boolean after) {}

    SnippetPane(List<ParagraphHit> hits) {
        super(13);
        this.hits = hits;
        if (hits.size() > PAGE_SIZE) {
            previous.getStyleClass().add("sort");
            next.getStyleClass().add("sort");
            previous.setOnAction(e -> show(current - 1));
            next.setOnAction(e -> show(current + 1));
            var navigation = new HBox(10, previous, position, next);
            navigation.setAlignment(Pos.CENTER);
            getChildren().add(navigation);
        }
        getChildren().add(rows);
        if (!hits.isEmpty()) show(0);
    }

    private void show(int index) {
        current = index;
        int count = Math.ceilDiv(hits.size(), PAGE_SIZE);
        previous.setDisable(index == 0);
        next.setDisable(index == count - 1);
        position.setText((index + 1) + " / " + count);
        var page = page(hits, index);
        rows.getChildren().clear();
        for (var hit : page) {
            var block = new VBox(10, label("第 " + hit.number() + " 段", "secondary"));
            block.getStyleClass().add("snippet");
            rows.getChildren().add(block);
            if (hit.text().length() <= WINDOW) {
                block.getChildren().add(highlight(excerpt(hit.text(), hit.query()), hit.query()));
            } else {
                // 长段落定位可能需要遍历全文。翻页后不再为旧卡片创建文本节点。
                CompletableFuture.supplyAsync(() -> excerpt(hit.text(), hit.query()))
                        .thenAccept(text -> Platform.runLater(() -> {
                            if (block.getParent() == rows) block.getChildren().add(highlight(text, hit.query()));
                        }));
            }
        }
    }

    static List<ParagraphHit> page(List<ParagraphHit> hits, int index) {
        int start = index * PAGE_SIZE;
        return hits.subList(start, Math.min(start + PAGE_SIZE, hits.size()));
    }

    static Excerpt excerpt(String text, String query) {
        if (text.length() <= WINDOW) return new Excerpt(text, false, false);
        int first = text.length();
        int last = 0;
        for (String term : query.split("(?U)\\s+")) {
            if (term.isEmpty()) continue;
            var pattern = Pattern.compile(term, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            var match = pattern.matcher(text).region(0, Math.min(text.length(), first + term.length()));
            if (match.find() && match.start() <= first) {
                last = match.start() == first ? Math.max(last, match.end()) : match.end();
                first = match.start();
            }
        }
        if (first == text.length()) first = 0;
        // 前面预留约四分之一作上下文。即使关键词包含大量双字符表情，也保留完整命中。
        int start = boundary(text, Math.clamp(first - WINDOW / 4, 0, text.length() - WINDOW));
        int end = boundary(text, Math.max(start + WINDOW, last));
        return new Excerpt(text.substring(start, end), start > 0, end < text.length());
    }

    private static int boundary(String text, int index) {
        return index > 0 && index < text.length() && Character.isLowSurrogate(text.charAt(index))
                && Character.isHighSurrogate(text.charAt(index - 1)) ? index - 1 : index;
    }

    private static TextFlow highlight(Excerpt excerpt, String query) {
        var body = new TextFlow();
        body.setLineSpacing(7);
        // 省略号是界面添加的标记，不参与关键词匹配。
        if (excerpt.before()) body.getChildren().add(new Text("…"));
        for (var part : KeywordHighlighter.segments(excerpt.text(), query)) {
            if (!part.highlighted()) {
                body.getChildren().add(new Text(part.text()));
                continue;
            }
            // TextFlow 内嵌的 Label 无法自动跨行，拆开连续长命中，同时限制密集命中的控件数。
            int start = 0;
            while (start < part.text().length()) {
                if (body.getChildren().size() >= 32) {
                    body.getChildren().add(new Text("…"));
                    return body;
                }
                int end = boundary(part.text(), Math.min(start + 16, part.text().length()));
                body.getChildren().add(label(part.text().substring(start, end), "match"));
                start = end;
            }
        }
        if (excerpt.after()) body.getChildren().add(new Text("…"));
        return body;
    }

    private static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }
}
