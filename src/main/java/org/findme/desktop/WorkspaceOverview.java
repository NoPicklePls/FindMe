package org.findme.desktop;

import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import org.findme.service.WorkspaceTasks;
import org.findme.storage.ExportReview;
import org.findme.storage.WorkspaceCatalog.Item;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static org.findme.desktop.OrganizePanel.line;
import static org.findme.desktop.WorkspacePage.Mode.*;
import static org.findme.desktop.WorkspacePage.button;

/** 从当前仍有权限的关联和导出基线生成概览，不另外存储文件路径与正文。 */
final class WorkspaceOverview {
    static final String STAR = "M12 3l2.9 5.9 6.5 1-4.7 4.5 1.1 6.4-5.8-3-5.8 3 1.1-6.4-4.7-4.5 6.5-1z";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private final WorkspacePage page;
    private final WorkspaceTasks tasks;
    private final Runnable review;

    WorkspaceOverview(WorkspacePage page, WorkspaceTasks tasks, Runnable review) {
        this.page = page;
        this.tasks = tasks;
        this.review = review;
    }

    static String time(Instant at) { return TIME.format(at); }

    static Label label(String text, String style) {
        var label = new Label(text);
        label.setMinWidth(0);
        label.setTooltip(new Tooltip(text));
        label.getStyleClass().add(style);
        return label;
    }

    static Region space() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    static ScrollPane scroll(Node body) {
        var scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinSize(0, 0);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return scroll;
    }

    Node view(boolean log) {
        var body = new VBox(16);
        body.setMinWidth(0);
        body.getStyleClass().add("ws-overview");
        var items = page.data.view().items();
        if (log) {
            body.getChildren().add(line(8, label("最近活动", "heading"), space(),
                    button("返回概览", "source-link", () -> page.go(OVERVIEW))));
            activity(body, items);
            return scroll(body);
        }
        var cards = page.data.recent();
        boolean recent = cards.stream().anyMatch(i -> i.openedAt() > 0);
        var add = button("添加文件", "source-primary", page::pick);
        add.setGraphic(Icon.line("M12 5v14M5 12h14", 14));
        body.getChildren().add(line(10, label(recent ? "继续上次工作" : "任务资料", "heading"), space(),
                button("最近活动", "ws-toggle", () -> page.go(ACTIVITY)), add));
        var tiles = new HBox(12);
        for (var item : cards) tiles.getChildren().add(tile(item));
        if (cards.isEmpty()) {
            var intro = new VBox(10, label("从你要做的事开始", "source-name"),
                    label("在上方描述任务，或直接从文件库选择资料。", "source-muted"),
                    button("试试「准备 Java 课设答辩」", "ws-toggle", () -> page.submitTask("准备 Java 课设答辩")));
            intro.setAlignment(Pos.CENTER);
            intro.getStyleClass().add("ws-empty");
            body.getChildren().add(intro);
        } else body.getChildren().add(tiles);

        var notices = new VBox(2);
        notices.getStyleClass().add("ws-notes");
        long fresh = tasks.newCount(page.selection(), false);
        if (fresh > 0) notices.getChildren().add(note(Icon.MESSAGE,
                "为「" + tasks.title() + "」找到 " + fresh + " 份新资料", "查看推荐", () -> page.go(TASK)));
        var pending = page.data.checks().stream().filter(ExportReview.Check::pending).toList();
        if (!pending.isEmpty()) {
            var first = pending.getFirst();
            String message = pending.size() == 1 ? first.original().getFileName()
                    + (first.state() == ExportReview.State.MISSING ? " 的原件已找不到" : " 在上次导出后有修改")
                    : pending.size() + " 份资料在导出后有变化";
            notices.getChildren().add(note(Icon.RESTORE, message, "复核", review));
        }
        if (!notices.getChildren().isEmpty()) body.getChildren().addAll(label("需要关注", "ws-subtitle"), notices);
        if (items.size() > cards.size()) {
            body.getChildren().add(line(6, label("相关资料", "ws-subtitle"), space(),
                    button("全部文件  ›", "source-link", () -> page.go(FILES))));
            var related = new VBox(3);
            page.data.related(cards, tasks.rows()).forEach(i -> related.getChildren().add(row(i)));
            body.getChildren().add(related);
        }
        return scroll(body);
    }

    private Node note(String icon, String text, String action, Runnable click) {
        var summary = label(text, "ws-summary");
        return line(10, Icon.line(icon, 17), summary, space(), button(action + "  ›", "source-link", click));
    }

    private ImageView image(Item item, int size) {
        var view = new ImageView();
        view.setFitWidth(size);
        view.setFitHeight(size);
        view.setPreserveRatio(true);
        page.icon(item.file().extension(), view::setImage);
        return view;
    }

    private Node cover(Item item) {
        var file = item.file();
        String type = file.extension().isEmpty() ? "FILE" : file.extension().toUpperCase(Locale.ROOT);
        var typeLabel = label(type, "ws-type");
        typeLabel.setMaxWidth(68);
        var heading = line(6, image(item, 22), typeLabel);
        var sheet = new VBox(6, heading);
        sheet.getStyleClass().add("ws-sheet");
        sheet.setMaxSize(132, 82);
        for (int width : new int[]{100, 84, 63}) {
            var stroke = new Region();
            stroke.setMaxWidth(width);
            stroke.getStyleClass().add("ws-stroke");
            sheet.getChildren().add(stroke);
        }
        var back = new Region();
        back.getStyleClass().add("ws-back");
        back.setMaxSize(132, 80);
        back.setRotate(-6);
        back.setTranslateX(-5);
        return new StackPane(back, sheet);
    }

    private Node tile(Item item) {
        var file = item.file();
        var illustration = new StackPane(cover(item));
        illustration.getStyleClass().add("ws-art");
        illustration.getStyleClass().add(switch (file.extension()) {
            case "ppt", "pptx", "pdf" -> "ws-peach";
            case "java", "py", "js", "xlsx" -> "ws-mint";
            default -> "ws-blue";
        });
        var pin = Icon.button(item.starred() ? "取消重点" : "标为重点", STAR);
        pin.getStyleClass().add("ws-star");
        pin.setTooltip(new Tooltip(pin.getAccessibleText()));
        pin.pseudoClassStateChanged(PseudoClass.getPseudoClass("active"), item.starred());
        pin.setOnAction(e -> page.star(item));
        StackPane.setAlignment(pin, Pos.TOP_RIGHT);
        var name = label(file.fileName(), "source-name");
        name.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        String caption = item.openedAt() > 0 ? time(Instant.ofEpochMilli(item.openedAt())) + " 打开"
                : time(file.lastModifiedTime()) + " 修改";
        var content = new VBox(5, illustration, name, label(caption, "source-muted"));
        content.setMinWidth(0);
        var tile = button("", "ws-tile", () -> page.edit(item));
        tile.setMinWidth(0);
        tile.setMaxWidth(Double.MAX_VALUE);
        tile.setAccessibleText(file.fileName());
        tile.setTooltip(new Tooltip(file.path().toString()));
        content.prefWidthProperty().bind(tile.widthProperty().subtract(6));
        tile.setGraphic(content);
        var box = new StackPane(tile, pin);
        box.setMinWidth(0);
        box.setPrefWidth(210);
        HBox.setHgrow(box, Priority.ALWAYS);
        return box;
    }

    private Node row(Item item) {
        var name = label(item.file().fileName(), "source-name");
        var date = label(time(item.file().lastModifiedTime()), "source-muted");
        date.setMinWidth(Region.USE_PREF_SIZE);
        var row = line(12, image(item, 28), name, space(), label(page.data.location(item), "source-muted"), date);
        var open = button("", "ws-related", () -> page.edit(item));
        open.setMinWidth(0);
        open.setMaxWidth(Double.MAX_VALUE);
        open.setAccessibleText(item.file().fileName());
        open.setTooltip(new Tooltip(item.file().path().toString()));
        row.prefWidthProperty().bind(open.widthProperty().subtract(26));
        open.setGraphic(row);
        return open;
    }

    private record Event(Instant at, String text) {}

    private void activity(VBox body, List<Item> items) {
        var events = new ArrayList<Event>();
        for (var item : items) {
            String name = item.file().fileName();
            if (item.openedAt() > 0) events.add(new Event(Instant.ofEpochMilli(item.openedAt()), "打开了 " + name));
            if (item.addedAt() > 0) events.add(new Event(Instant.ofEpochMilli(item.addedAt()), "加入了 " + name));
            events.add(new Event(item.file().lastModifiedTime(), "原件修改 · " + name));
        }
        for (var check : page.data.checks()) {
            events.add(new Event(check.baseline().time(), "导出了 " + check.original().getFileName()));
        }
        if (events.isEmpty()) body.getChildren().add(label("暂无活动", "source-muted"));
        events.stream().sorted(Comparator.comparing(Event::at).reversed()).limit(50)
                .forEach(e -> body.getChildren().add(line(16, label(time(e.at()), "source-muted"), label(e.text(), "ws-summary"))));
    }
}
