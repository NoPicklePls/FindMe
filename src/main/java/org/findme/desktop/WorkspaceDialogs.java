package org.findme.desktop;

import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import org.findme.model.FileMetadata;
import org.findme.search.SearchFilter;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.Tag;
import org.findme.storage.WorkspaceStore.Workspace;
import org.findme.workspace.FileClassifier.Category;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.findme.desktop.OrganizePanel.line;
import static org.findme.desktop.WorkspacePage.button;

/** 只在用户要修改文件时展开。分类单选，标签多选。 */
final class WorkspaceDialogs extends StackPane {
    private final WorkspacePage page;
    private final Label error = new Label();

    WorkspaceDialogs(WorkspacePage page) {
        this.page = page;
        setVisible(false);
        managedProperty().bind(visibleProperty());
        getStyleClass().add("source-overlay");
        error.getStyleClass().add("source-error");
        error.setWrapText(true);
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());
        setOnMouseClicked(e -> { if (e.getTarget() == this) page.cancelDialog(); });
    }

    void hide() {
        setVisible(false);
        getChildren().clear();
    }

    void error(String message) { error.setText(message); }

    private void show(String title, Node body, String action, Runnable confirm, boolean delete) {
        present(title, body, action, confirm, delete, "取消", page::cancelDialog);
    }

    Button present(String title, Node body, String action, Runnable confirm, boolean delete,
                   String backText, Runnable onBack) {
        error.setText("");
        var heading = new Label(title);
        heading.setTooltip(new Tooltip(title));
        heading.getStyleClass().add("heading");
        var back = button(backText, "source-link", onBack);
        var ok = button(action, delete ? "source-delete" : "source-primary", confirm);
        ok.setId("ws-submit");
        var footer = line(12, back, ok);
        if (onBack == null) footer.getChildren().remove(back);
        footer.setAlignment(Pos.CENTER_RIGHT);
        var card = new VBox(16, heading, body, error, footer);
        card.getStyleClass().addAll("source-panel", "ws-dialog");
        card.setMaxSize(490, USE_PREF_SIZE);
        card.setMinHeight(0);
        VBox.setVgrow(body, Priority.ALWAYS);
        getChildren().setAll(card);
        setVisible(true);
        if (onBack == null) ok.requestFocus();
        else back.requestFocus();
        return ok;
    }

    private void name(String title, String original, String hint, Consumer<String> confirm) {
        var field = new TextField(original);
        field.setId("ws-name");
        field.setPromptText(hint);
        field.setAccessibleText(title);
        Runnable submit = () -> confirm.accept(field.getText());
        field.setOnAction(e -> submit.run());
        show(title, field, "保存", submit, false);
        field.requestFocus();
        field.selectAll();
    }

    void workspace(Workspace old) {
        var store = page.store;
        if (old != null) {
            name("重命名工作区", old.name(), "输入新名称", value ->
                    page.save(() -> store.rename(old.id(), value), "工作区已重命名"));
            return;
        }
        var field = new TextField();
        field.setPromptText("例如，Java 课程设计");
        field.setId("ws-name");
        var rules = FilingControls.instructions("");
        Runnable create = () -> {
            String value = field.getText(), text = rules.getText();
            page.saveSpace(() -> store.create(value,text).id(), "工作区已创建");
        };
        field.setOnAction(e -> create.run());
        show("新建工作区",new VBox(10,field,new Label("整理要求（可选）"),rules,
                new Label("开启云端整理后，要求会随分类请求发送。")), "保存", create, false);
        field.requestFocus();
    }

    void category(Category old, long parent) {
        long space = page.data.active().id();
        var catalog = page.catalog;
        String title = old != null ? "重命名分类" : parent == 0 ? "新建一级分类" : "新建子分类";
        name(title, old == null ? "" : old.name(), "输入分类名称", value -> page.save(() -> {
            if (old == null) catalog.createCategory(space, parent, value);
            else catalog.renameCategory(space, old.id(), value);
        }, "分类已保存"));
    }

    void tag(Tag old, long scope) {
        var catalog = page.catalog;
        String label = scope == 0 ? "全局标签" : "工作区标签";
        name((old == null ? "新建" : "重命名") + label, old == null ? "" : old.name(),
                scope == 0 ? "所有工作区可使用，例如本周待交" : "仅当前工作区使用，例如答辩要用",
                value -> page.save(() -> {
                    if (old == null) catalog.createTag(scope, value);
                    else catalog.renameTag(scope, old.id(), value);
                }, "标签已保存"));
    }

    private void confirm(String title, String note, WorkspacePage.Write operation) {
        var label = new Label(note);
        label.setWrapText(true);
        show(title, label, "确认删除", () -> page.save(operation, "已删除，原件保留"), true);
    }

    void deleteWorkspace(Workspace space) {
        var store = page.store;
        confirm("删除「" + space.name() + "」？", "清除本工作区、分类、专属标签和文件关联，保留磁盘原件与其他工作区。",
                () -> store.delete(space.id()));
    }

    void deleteCategory(Category category) {
        long id = page.data.active().id();
        var catalog = page.catalog;
        confirm("删除「" + category.name() + "」？", "同时删除下属分类。相关文件回到未分类，保留所有标签和原件。",
                () -> catalog.deleteCategory(id, category.id()));
    }

    void deleteTag(Tag tag) {
        var catalog = page.catalog;
        confirm("删除「" + tag.name() + "」？",
                (tag.global() ? "所有工作区" : "当前工作区") + "中的该标签及其标记将被清除，文件仍保留。",
                () -> catalog.deleteTag(tag.workspaceId(), tag.id()));
    }

    void edit(Item item) {
        var view = page.data.views().get(item.workspaceId());
        var path = new Label(item.file().path().toString());
        path.getStyleClass().add("source-muted");
        path.setTooltip(new Tooltip(path.getText()));
        var options = new ComboBox<Category>();
        options.setId("ws-category");
        options.setAccessibleText("文件分类");
        options.setMaxWidth(Double.MAX_VALUE);
        options.setConverter(new StringConverter<>() {
            @Override public String toString(Category c) {
                return c == null ? "" : WorkspaceData.title(view, c);
            }
            @Override public Category fromString(String text) { throw new UnsupportedOperationException(); }
        });
        options.getItems().add(new Category(0, 0, "未分类"));
        options.getItems().addAll(view.categories());
        options.getSelectionModel().select(options.getItems().stream()
                .filter(c -> c.id() == item.categoryId()).findFirst().orElse(options.getItems().getFirst()));
        var tags = new HashSet<>(item.tags());
        var marks = new FlowPane(13, 9);
        for (var tag : view.tags()) {
            var check = new CheckBox((tag.global() ? "全局 · " : "") + tag.name());
            check.setSelected(tags.contains(tag.id()));
            check.setOnAction(e -> {
                if (check.isSelected()) tags.add(tag.id());
                else tags.remove(tag.id());
            });
            marks.getChildren().add(check);
        }
        if (view.tags().isEmpty()) marks.getChildren().add(new Label("可在侧栏新建标签"));
        var scroll = new ScrollPane(marks);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(66);
        scroll.setMinHeight(36);
        var space = page.data.spaces().stream().filter(s -> s.id() == item.workspaceId()).findFirst().orElseThrow();
        var file = item.file();
        var tools = page.actions.toolbar(new LibrarySearch.Result(file, "", List.of()));
        var store = page.store;
        tools.getChildren().add(button("移出", "source-link", () ->
                page.save(() -> store.remove(item.workspaceId(), file), "已移出工作区，原件保留")));
        String origin = switch (item.origin()) {
            case AUTO -> "自动分类";
            case MANUAL -> "手动选择";
            case PENDING -> "尚未分类";
        };
        var body = new VBox(11, path, new Label(space.name() + "   ·   " + origin), options,
                new Label("标签"), scroll, tools);
        body.setMinHeight(0);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        show(file.fileName(), body, "完成", () -> page.saveFile(item, options.getValue().id(), tags), false);
    }

    void pick() {
        var search = page.searchService();
        var store = page.store;
        long id = page.data.active().id();
        var existing = page.data.view().items().stream().map(item -> item.file().path()).collect(Collectors.toSet());
        var field = new TextField();
        field.setPromptText("按文件名搜索已授权的文件库");
        var list = new ListView<FileMetadata>();
        list.setId("ws-choices");
        list.setPlaceholder(new Label("正在读取文件库…"));
        list.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        list.setPrefHeight(208);
        list.setMinHeight(80);
        list.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(FileMetadata file, boolean empty) {
                super.updateItem(file, empty);
                setText(empty ? null : file.fileName() + "    ·    " + file.path().getParent());
                setTooltip(empty ? null : new Tooltip(file.path().toString()));
            }
        });
        var hint = new Label("按住 Ctrl 可多选。仅添加关联，原件位置不变。");
        hint.getStyleClass().add("source-muted");
        var body = new VBox(10, field, list, hint);
        VBox.setVgrow(list, Priority.ALWAYS);
        show("添加到「" + page.data.active().name() + "」", body, "加入工作区", () -> {
            var chosen = List.copyOf(list.getSelectionModel().getSelectedItems());
            if (chosen.isEmpty()) { error("请先选择文件"); return; }
            page.saveSpace(() -> {
                int added = 0;
                for (var file : chosen) {
                    try {
                        if (store.add(id, file)) added++;
                    } catch (IOException | IllegalArgumentException stale) {
                        // 其他选项仍可加入，最后报告未加入的数量。
                    }
                }
                if (added != chosen.size()) throw new IOException("已加入 " + added + " 份，另有 "
                        + (chosen.size() - added) + " 份已存在或失效，请关闭并刷新");
                return id;
            }, "已加入 " + chosen.size() + " 份文件");
        }, false);
        field.requestFocus();
        page.submit(() -> search.byName("", SearchFilter.ALL).stream()
                .filter(f -> !existing.contains(f.path())).toList(), rows -> {
            list.setPlaceholder(new Label("没有可添加的文件，可在文件查找页管理来源"));
            Runnable filter = () -> {
                String keyword = field.getText().strip().toLowerCase(Locale.ROOT);
                list.setItems(FXCollections.observableList(rows.stream()
                        .filter(f -> f.fileName().toLowerCase(Locale.ROOT).contains(keyword)).toList()));
            };
            field.textProperty().addListener((o, old, value) -> filter.run());
            filter.run();
        });
    }
}
