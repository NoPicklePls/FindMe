package org.findme.desktop;

import javafx.beans.property.SimpleBooleanProperty;
import javafx.collections.FXCollections;
import javafx.scene.control.*;
import javafx.scene.control.cell.CheckBoxListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.util.StringConverter;
import org.findme.service.WorkspaceData;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceExporter;
import org.findme.workspace.ExportPlan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.findme.desktop.OrganizePanel.line;
import static org.findme.desktop.WorkspacePage.button;

final class ExportDialog {
    private record Choice(Item item, SimpleBooleanProperty selected) {}

    private final WorkspacePage page;
    private final WorkspaceDialogs dialogs;
    private final WorkspaceData data;
    private final List<Item> visible;
    private final boolean global;
    private final ComboBox<String> scope = new ComboBox<>();
    private final ComboBox<String> layout = new ComboBox<>();
    private final ComboBox<String> format = new ComboBox<>();
    private final ListView<Choice> files = new ListView<>();
    private final Label count = new Label();
    private final VBox form;
    private Button next;

    ExportDialog(WorkspacePage page, WorkspaceDialogs dialogs, List<Item> rows, String title, boolean global) {
        this.page = page;
        this.dialogs = dialogs;
        this.data = page.data;
        this.visible = rows;
        this.global = global;
        scope.getItems().add("当前结果 · " + title);
        scope.getItems().add("整个工作区 · " + data.active().name());
        scope.setAccessibleText("导出范围");
        scope.setId("export-scope");
        scope.setMaxWidth(Double.MAX_VALUE);
        scope.setMinWidth(0);
        HBox.setHgrow(scope, Priority.ALWAYS);
        layout.getItems().addAll("按分类", "按标签", "平铺");
        layout.setId("export-layout");
        layout.setAccessibleText("目录结构");
        layout.getSelectionModel().selectFirst();
        format.getItems().addAll("文件夹", "ZIP");
        format.setId("export-format");
        format.setAccessibleText("输出格式");
        format.getSelectionModel().selectFirst();
        var options = line(8, scope, layout, format);
        var all = button("全选", "source-link", () -> mark(true));
        var none = button("清空", "source-link", () -> mark(false));
        count.getStyleClass().add("source-muted");
        var selection = line(12, all, none, count);
        files.setId("export-files");
        files.setPlaceholder(new Label("当前范围没有文件"));
        var labels = new StringConverter<Choice>() {
            @Override public String toString(Choice c) {
                var item = c.item();
                String prefix = global ? data.spaces().stream().filter(w -> w.id() == item.workspaceId())
                        .findFirst().orElseThrow().name() + "  ·  " : "";
                Path parent = item.file().path().getParent();
                return prefix + item.file().fileName() + "     ·     "
                        + (parent.getFileName() == null ? parent : parent.getFileName());
            }
            @Override public Choice fromString(String text) { throw new UnsupportedOperationException(); }
        };
        files.setCellFactory(v -> new CheckBoxListCell<>(Choice::selected, labels) {
            @Override public void updateItem(Choice choice, boolean empty) {
                super.updateItem(choice, empty);
                setTooltip(empty ? null : new Tooltip(choice.item().file().path().toString()));
            }
        });
        files.setPrefHeight(202);
        files.setMinHeight(76);
        VBox.setVgrow(files, Priority.ALWAYS);
        form = new VBox(10, options, selection, files);
        scope.setOnAction(e -> resetSelection());
        scope.getSelectionModel().select(rows.isEmpty() ? 1 : 0);
        resetSelection();
    }

    private void resetSelection() {
        var items = scope.getSelectionModel().getSelectedIndex() == 0 ? visible : data.view().items();
        files.getItems().clear();
        for (var item : items) {
            var choice = new Choice(item, new SimpleBooleanProperty(true));
            choice.selected().addListener((o, old, value) -> update(value ? 1 : -1));
            files.getItems().add(choice);
        }
        selected = 0;
        update(items.size());
    }

    private int selected;
    private void update(int delta) {
        selected += delta;
        count.setText("已选 " + selected + " / " + files.getItems().size());
        if (next != null) next.setDisable(selected == 0);
    }

    private void mark(boolean value) {
        files.getItems().forEach(c -> c.selected().set(value));
    }

    void select() {
        next = dialogs.present("导出文件", form, "预览清单", this::prepare, false, "取消", page::cancelDialog);
        update(0);
    }

    private void prepare() {
        var items = files.getItems().stream().filter(c -> c.selected().get()).map(Choice::item).toList();
        var mode = ExportPlan.Layout.values()[layout.getSelectionModel().getSelectedIndex()];
        String name = global && scope.getSelectionModel().getSelectedIndex() == 0
                ? "跨工作区导出" : data.active().name();
        var repo = page.repository;
        page.runBusy(() -> new ExportPlan(name, mode, items, data.views(), repo.sources().values()), this::preview);
    }

    private void preview(ExportPlan plan) {
        boolean zip = format.getSelectionModel().getSelectedIndex() == 1;
        var copies = plan.copies();
        var rows = new ArrayList<String>();
        for (var copy : copies) rows.add(copy.relative().toString());
        for (String issue : plan.skipped()) rows.add("跳过  ·  " + issue);
        var summary = new Label(copies.size() + " 份副本    ·    " + SearchResults.size(plan.bytes())
                + (zip ? "（压缩前）" : "") + "    ·    跳过 " + plan.skipped().size() + " 份");
        String hint = plan.skipped().isEmpty() ? "仅复制已授权正文的文件。重名时自动编号，保留原件。"
                : "已跳过仅授权文件信息的项目。可在文件来源中调整正文权限。";
        var body = new VBox(12, summary, details(rows), new Label(hint));
        var export = dialogs.present(plan.name() + (zip ? ".zip" : "  /"), body, "选择位置并导出", () -> {
            var chooser = new DirectoryChooser();
            chooser.setTitle("选择保存位置");
            var folder = chooser.showDialog(page.getScene().getWindow());
            if (folder != null && dialogs.isVisible() && page.repository != null) {
                write(plan, folder.toPath(), zip);
            }
        }, false, "上一步", this::select);
        export.setDisable(copies.isEmpty());
    }

    void write(ExportPlan plan, Path directory, boolean zip) {
        var exporter = new WorkspaceExporter(page.repository);
        dialogs.present("导出文件", new Label("正在生成独立副本…"), "关闭", page::cancelDialog, false, null, null);
        page.runBusy(() -> exporter.export(plan, directory, zip), result -> {
            var path = new Label(result.output() == null ? "没有生成文件" : result.output().toString());
            path.setWrapText(true);
            path.setTooltip(new Tooltip(path.getText()));
            path.setMaxHeight(72);
            var body = new VBox(12, path);
            if (!result.issues().isEmpty()) body.getChildren().add(details(result.issues()));
            String title = "已导出 " + result.count() + " 份副本";
            if (!result.issues().isEmpty()) title += "  ·  " + result.issues().size() + " 条提示";
            page.exportCompleted();
            dialogs.present(title, body, "完成", page::cancelDialog, false, null, null);
        });
    }

    private ListView<String> details(List<String> rows) {
        var list = new ListView<>(FXCollections.observableList(rows));
        list.setId("export-details");
        list.setPrefHeight(204);
        list.setMinHeight(80);
        list.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty ? null : value);
                setTooltip(empty ? null : new Tooltip(value));
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        return list;
    }
}
