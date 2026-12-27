package org.findme.desktop;

import javafx.animation.FadeTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.util.Duration;
import org.findme.access.AccessLevel;
import org.findme.desktop.LocalLibrary.Source;
import org.findme.model.ScanResult;

import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 查找页内的文件来源面板。只在用户确认表单后提交授权。 */
final class SourceManager extends StackPane {
    private final SourceController controller;
    private final Consumer<Boolean> switchLibrary;
    private final Runnable focusSearch;
    private final VBox sheet = new VBox();
    private final Label error = label("", "source-error");
    private final VBox list = new VBox(12);
    private final VBox rows = new VBox(8);
    private final Button refreshAll = button("全部刷新", "source-link");
    private final Button change = button("", "source-link");
    private final Button close = Icon.button("关闭来源管理", "M6 6l12 12M6 18 18 6");
    private final StackPane panel = new StackPane(sheet, close);
    private final Map<Long, Label> progressLabels = new HashMap<>();
    private final Label summary = label("", "source-muted");
    private boolean demo;

    SourceManager(SourceController controller, CloseBehavior settings, Consumer<Boolean> switchLibrary,
                  Runnable focusSearch) {
        this.controller = controller;
        this.switchLibrary = switchLibrary;
        this.focusSearch = focusSearch;
        getStyleClass().add("source-overlay");
        setVisible(false);
        managedProperty().bind(visibleProperty());
        panel.setMaxWidth(540);
        panel.getStyleClass().add("source-panel");
        panel.setMinHeight(0);
        sheet.setMinHeight(0);
        getChildren().add(panel);
        close.getStyleClass().add("source-close");
        close.setOnAction(e -> dismiss());
        setAlignment(close, Pos.TOP_RIGHT);
        setMargin(close, new Insets(20, 18, 0, 0));
        setOnMouseClicked(e -> {
            if (e.getTarget() == this && showingList()) dismiss();
        });
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                if (showingList()) dismiss();
                else if (!sheet.isDisabled()) show(list);
                e.consume();
            }
        });
        error.setWrapText(true);
        error.setMaxHeight(70);
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());

        var heading = label("文件来源", "heading");
        grow(heading);
        var add = button("添加来源", "source-primary");
        add.setGraphic(Icon.line("M12 4v16M4 12h16", 16));
        add.setOnAction(e -> chooseFolder(demo));
        var top = line(12, heading, add);
        top.setPadding(new Insets(0, 40, 0, 0));
        grow(summary);
        refreshAll.setOnAction(e -> controller.sources().forEach(controller::refresh));
        change.setOnAction(e -> {
            dismiss();
            switchLibrary.accept(!demo);
        });
        var tray = new CheckBox("关闭窗口后留在系统托盘");
        tray.setSelected(settings.keepRunning());
        tray.setDisable(!settings.available());
        tray.setOnAction(e -> {
            try {
                settings.setKeepRunning(tray.isSelected());
                error.setText("");
            } catch (IOException ex) {
                tray.setSelected(settings.keepRunning());
                error.setText("未能保存关闭偏好，请检查数据目录权限");
            }
        });
        var spacer = new Region();
        grow(spacer);
        var bottom = line(8, tray, spacer, change);
        bottom.getStyleClass().add("source-footer");
        list.setPadding(new Insets(20, 24, 18, 24));
        list.getChildren().addAll(top, line(8, summary, refreshAll), scroll(rows), bottom);
    }

    void open(boolean demo) {
        this.demo = demo;
        show(list);
        controller.load();
    }

    void chooseFolder(boolean demo) {
        var chooser = new DirectoryChooser();
        chooser.setTitle("选择要添加的文件夹");
        var folder = chooser.showDialog(getScene().getWindow());
        if (folder != null) {
            this.demo = demo;
            edit(folder.toPath(), null);
        }
    }

    void edit(Path root, Source source) {
        String name = source == null ? root.getFileName() == null ? "本地磁盘" : root.getFileName().toString()
                : source.name();
        var form = new SourceForm(root, name, source == null ? null : source.config(), (alias, config) -> {
            pending(true);
            controller.save(source, alias, config, this::saved, this::failed);
        }, () -> show(list));
        show(form);
        form.applyCss();
        form.focusName();
    }

    private void saved() {
        pending(false);
        demo = false;
        switchLibrary.accept(false);
        show(list);
    }

    private void failed(String message) {
        pending(false);
        error.setText(message);
    }

    private void pending(boolean saving) {
        sheet.setDisable(saving);
        close.setDisable(saving);
        error.setText("");
    }

    private void dismiss() {
        if (sheet.isDisabled()) return;
        setVisible(false);
        sheet.getChildren().clear();
        focusSearch.run();
    }

    private void show(Region page) {
        boolean opening = !isVisible();
        int maxHeight = page.getStyleClass().contains("source-confirm") ? 236 : 542;
        panel.maxHeightProperty().bind(javafx.beans.binding.Bindings.min(maxHeight, heightProperty().subtract(48)));
        error.setText("");
        VBox.setMargin(error, new Insets(0, 24, 15, 24));
        VBox.setVgrow(page, Priority.ALWAYS);
        page.setMinHeight(0);
        sheet.getChildren().setAll(page, error);
        setVisible(true);
        update();
        close.requestFocus();
        if (opening) {
            var fade = new FadeTransition(Duration.millis(160), this);
            fade.setFromValue(0);
            fade.setToValue(1);
            fade.play();
        }
    }

    private boolean showingList() {
        return isVisible() && sheet.getChildren().contains(list);
    }

    // 扫描中只更新文字，保留滚动位置和已经打开的操作菜单。
    void updateProgress() {
        if (!showingList()) return;
        if (progressLabels.size() != controller.busyCount()
                || !progressLabels.keySet().stream().allMatch(controller::refreshing)) {
            update();
            return;
        }
        progressLabels.forEach((id, label) -> label.setText(controller.status(id)));
    }

    void update() {
        if (!showingList()) return;
        var sources = controller.sources();
        change.setText(demo ? "返回我的文件库" : "切换到样例库");
        summary.setText("我的文件库   ·   " + sources.size() + " 个来源   ·   "
                + sources.stream().mapToLong(Source::count).sum() + " 个文件");
        refreshAll.setDisable(sources.stream().noneMatch(s -> !s.paused() && !controller.refreshing(s.id())));
        rows.getChildren().clear();
        progressLabels.clear();
        if (!controller.problem().isEmpty()) {
            var retry = button("重新连接", "source-link");
            retry.setOnAction(e -> controller.load());
            rows.getChildren().addAll(label(controller.problem(), "source-error"), retry);
        } else if (sources.isEmpty()) {
            var empty = new VBox(12, Icon.line(Icon.FOLDER, 32), label("还没有文件来源", "panel-title"),
                    label("添加文件夹后，可以随时修改权限或移除来源。", "source-muted"));
            empty.setAlignment(Pos.CENTER);
            empty.setPadding(new Insets(58, 0, 0, 0));
            rows.getChildren().add(empty);
        }
        for (Source source : sources) rows.getChildren().add(row(source));
    }

    private VBox row(Source source) {
        var name = label(source.name(), "source-name");
        name.setGraphic(Icon.line(Icon.FOLDER, 19));
        grow(name);
        var more = button("•••", "source-more");
        more.setAccessibleText(source.name() + " 的更多操作");
        var menu = new ContextMenu();
        var refresh = item("立即刷新", () -> controller.refresh(source));
        refresh.setDisable(source.paused() || controller.refreshing(source.id()));
        var rebuild = item("重建索引", () -> controller.rebuild(source));
        rebuild.setDisable(refresh.isDisable() || !source.online());
        var edit = item("修改名称与权限", () -> edit(source.config().root(), source));
        var pause = item(source.paused() ? "恢复使用" : "暂停使用", () -> {
            pending(true);
            controller.pause(source, this::saved, this::failed);
        });
        menu.getItems().addAll(refresh, rebuild, edit, pause, item("移除来源", () -> confirmRemove(source)));
        more.setContextMenu(menu);
        more.setOnAction(e -> menu.show(more, javafx.geometry.Side.BOTTOM, 0, 0));
        var path = label(source.config().root().toString(), "source-muted");
        path.setTooltip(new Tooltip(path.getText()));
        var details = label(source.count() + " 个文件   ·   " + permission(source), "source-muted");
        grow(details);
        var failures = controller.issues(source.id());
        var footer = line(6, details);
        if (!failures.isEmpty()) {
            var issues = button(failures.size() + " 项失败  ›", "source-problems");
            issues.setOnAction(e -> failureList(source, failures));
            footer.getChildren().add(issues);
        } else if (source.updated() != null && !controller.refreshing(source.id())) {
            var format = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());
            footer.getChildren().add(label(format.format(source.updated()) + " 更新", "source-muted"));
        }
        var status = label(status(source), controller.refreshing(source.id()) ? "source-busy" : "source-muted");
        if (controller.refreshing(source.id())) progressLabels.put(source.id(), status);
        status.setMaxWidth(230);
        var row = new VBox(5, line(9, name, status, more), path, footer);
        String warning = controller.warning(source.id());
        if (!warning.isBlank()) row.getChildren().add(label(warning, "source-problems"));
        else if (controller.watching(source.id()) && !controller.refreshing(source.id())) {
            var indicator = label("实时监听", "source-live");
            indicator.setGraphic(new javafx.scene.shape.Circle(3, javafx.scene.paint.Color.web("#319775")));
            indicator.setTooltip(new Tooltip("运行时自动更新。若结果有遗漏，可在右上角菜单中刷新或重建索引。"));
            var changes = label(controller.detail(source.id()), "source-muted");
            changes.setTooltip(new Tooltip("最近一次更新的文件数量，改名和移动按移除旧路径、添加新路径计算。"));
            row.getChildren().add(line(16, indicator, changes));
        }
        row.getStyleClass().add("source-row");
        return row;
    }

    private String status(Source source) {
        if (controller.refreshing(source.id())) return controller.status(source.id());
        if (source.paused()) return "已暂停";
        if (!source.online()) return "暂时离线";
        if (!controller.status(source.id()).isBlank()) return controller.status(source.id());
        return source.updated() == null ? "待刷新" : "已更新";
    }

    private static String permission(Source source) {
        if (!source.config().directoryLevels().isEmpty()) return "按目录授权";
        return source.config().level() == AccessLevel.CONTENT ? "含正文检索" : "仅文件信息";
    }

    private void confirmRemove(Source source) {
        var confirm = button("确认移除", "source-delete");
        confirm.setOnAction(e -> {
            pending(true);
            controller.remove(source, this::saved, this::failed);
        });
        var cancel = button("取消", "source-link");
        cancel.setOnAction(e -> show(list));
        var name = label("移除“" + source.name() + "”？", "heading");
        name.setTooltip(new Tooltip(source.name()));
        var note = label("清除这个来源的授权、文件记录、正文索引及工作区关联。磁盘上的原文件会保留。", "source-muted");
        note.setWrapText(true);
        var page = new VBox(16, name, note, line(12, cancel, confirm));
        page.getStyleClass().add("source-confirm");
        page.setPadding(new Insets(40));
        page.setAlignment(Pos.CENTER_LEFT);
        show(page);
        cancel.requestFocus();
    }

    private void failureList(Source source, List<ScanResult.Failure> failures) {
        var back = button("返回文件来源", "source-link");
        back.setOnAction(e -> show(list));
        var entries = new javafx.scene.control.ListView<ScanResult.Failure>();
        entries.getStyleClass().add("source-issues");
        entries.getItems().setAll(failures);
        entries.setCellFactory(view -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(ScanResult.Failure item, boolean empty) {
                super.updateItem(item, empty);
                setGraphic(null);
                if (empty || item == null) return;
                var path = label(item.path().toString(), "source-name");
                var reason = label(item.reason(), "source-problems");
                path.setWrapText(true);
                reason.setWrapText(true);
                var box = new VBox(5, path, reason);
                box.maxWidthProperty().bind(widthProperty().subtract(30));
                setGraphic(box);
            }
        });
        VBox.setVgrow(entries, Priority.ALWAYS);
        var page = new VBox(14, label("未能处理的文件", "heading"), label(source.name(), "source-muted"), entries, back);
        page.setPadding(new Insets(24));
        show(page);
    }

    private static MenuItem item(String title, Runnable action) {
        var item = new MenuItem(title);
        item.setOnAction(e -> action.run());
        return item;
    }

    private static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        return label;
    }

    private static Button button(String name, String style) {
        var button = new Button(name);
        button.getStyleClass().add(style);
        return button;
    }

    private static HBox line(double gap, Node... nodes) {
        var row = new HBox(gap, nodes);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static void grow(Region region) {
        region.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(region, Priority.ALWAYS);
    }

    private static ScrollPane scroll(Region content) {
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(0);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return scroll;
    }
}
