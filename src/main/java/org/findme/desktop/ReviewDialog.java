package org.findme.desktop;

import javafx.collections.FXCollections;
import javafx.scene.control.*;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.findme.storage.ExportReview;
import org.findme.storage.ExportReview.Check;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** 显示最近一次导出的去向。复核仅记录本次看到的状态。 */
final class ReviewDialog {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private final WorkspacePage page;
    private final WorkspaceDialogs dialogs;
    private final ExportReview service;

    ReviewDialog(WorkspacePage page, WorkspaceDialogs dialogs, ExportReview service) {
        this.page = page;
        this.dialogs = dialogs;
        this.service = service;
    }

    private static String status(Check c) {
        String text = switch (c.state()) {
            case SAME -> "属性未变";
            case CHANGED -> "原件已变更";
            case MISSING -> "原路径不存在";
            case UNAVAILABLE -> "暂无法核对";
        };
        return !c.pending() && !c.observed().isEmpty() && c.state() != ExportReview.State.SAME
                ? text + " · 已复核" : text;
    }

    void show(List<Check> checks) {
        long pending = checks.stream().filter(Check::pending).count();
        var summary = new Label(pending + " 份待复核    ·    按当前工作区每份原件的最近一次导出核对");
        summary.getStyleClass().add("source-muted");
        var list = new ListView<>(FXCollections.observableList(checks));
        list.setId("review-files");
        list.setPlaceholder(new Label("暂无可核对的导出记录"));
        list.setMinHeight(82);
        list.setPrefHeight(165);
        VBox.setVgrow(list, Priority.ALWAYS);
        list.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(Check c, boolean empty) {
                super.updateItem(c, empty);
                setText(empty ? null : status(c) + "     " + c.original().getFileName());
                setTooltip(empty ? null : new Tooltip(c.original().toString()));
            }
        });
        var original = new Label();
        var output = new Label();
        var entry = new Label();
        var detail = new VBox(5, original, output, entry);
        detail.setVisible(!checks.isEmpty());
        detail.managedProperty().bind(detail.visibleProperty());
        var body = new VBox(10, summary, list, detail, new Label("复核只记录本次状态。需要新版副本时，请重新导出。"));
        var confirm = dialogs.present("导出复核", body, "标记已复核", () -> {
            var selected = list.getSelectionModel().getSelectedItem();
            if (selected != null && selected.pending()) {
                page.save(() -> service.acknowledge(selected), "已复核，导出副本保持不变");
            }
        }, false, "关闭", page::cancelDialog);
        confirm.setDisable(true);
        list.getSelectionModel().selectedItemProperty().addListener((o, old, c) -> {
            confirm.setDisable(c == null || !c.pending());
            if (c == null) return;
            var base = c.baseline();
            describe(original, "原件    " + c.original());
            describe(output, (base.zip() ? "ZIP    " : "目录    ") + base.destination());
            describe(entry, TIME.format(base.time()) + "    ·    " + base.entry()
                    + (base.copies() > 1 ? " 等 " + base.copies() + " 份副本" : ""));
        });
        list.getSelectionModel().selectFirst();
    }

    private static void describe(Label label, String value) {
        label.setText(value);
        label.setTooltip(new Tooltip(value));
    }
}
