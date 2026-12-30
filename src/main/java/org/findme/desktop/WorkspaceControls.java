package org.findme.desktop;

import javafx.collections.FXCollections;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.findme.desktop.OrganizedFiles.Row;
import org.findme.model.FileMetadata;
import org.findme.service.LibrarySearch;
import org.findme.storage.WorkspaceStore.Workspace;
import org.findme.storage.WorkspaceStore;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;

import static org.findme.desktop.OrganizePanel.line;

/** 工作区基础操作。新建和加入分成两次明确的点击，移除只解除关联。 */
final class WorkspaceControls extends VBox {
    private final OrganizePanel panel;
    private final WorkspaceStore store;
    private Workspace selected;
    private FileMetadata target;
    private boolean editing;

    WorkspaceControls(OrganizePanel panel, WorkspaceStore store) {
        super(10);
        this.panel = panel;
        this.store = store;
    }

    void open(FileMetadata target) {
        this.target = target;
        load(selected == null ? 0 : selected.id(), "");
    }

    void refresh(List<LibrarySearch.Result> rows, boolean saving) {
        if (target != null && rows.stream().noneMatch(row -> row.file().equals(target))) {
            target = null;
            panel.message("原选择已失效，请返回查找页重新选择文件", false);
        }
        if (!editing && !saving) load(selected == null ? 0 : selected.id(), "");
    }

    private record View(List<Workspace> spaces, Workspace current, List<Row> members) {}

    private void load(long id, String notice) {
        editing = false;
        panel.message("正在读取工作区…", false);
        panel.members(List.of(), "", null);
        panel.run(() -> {
            var spaces = store.list();
            var current = spaces.stream().filter(space -> space.id() == id).findFirst()
                    .orElse(spaces.isEmpty() ? null : spaces.getFirst());
            var members = current == null ? List.<Row>of() : store.files(current.id()).stream()
                    .map(file -> new Row(file, file.extension().isBlank() ? "文件"
                            : file.extension().toUpperCase(Locale.ROOT))).toList();
            return new View(spaces, current, members);
        }, false, view -> render(view, notice), () -> getChildren().setAll(
                button("重新读取工作区", "source-link", () -> load(id, ""))));
    }

    private void render(View view, String notice) {
        selected = view.current();
        getChildren().clear();
        if (selected == null) {
            panel.message(notice, false);
            editor(null);
            return;
        }
        long id = selected.id();
        var picker = new ComboBox<>(FXCollections.observableList(view.spaces()));
        picker.setId("workspace-picker");
        picker.setAccessibleText("选择工作区");
        picker.setConverter(new StringConverter<>() {
            @Override public String toString(Workspace item) { return item == null ? "" : item.name(); }
            @Override public Workspace fromString(String name) { throw new UnsupportedOperationException(); }
        });
        picker.setMaxWidth(Double.MAX_VALUE);
        picker.setMinWidth(0);
        HBox.setHgrow(picker, Priority.ALWAYS);
        picker.setValue(selected);
        picker.setTooltip(new Tooltip(selected.name()));
        picker.setOnAction(e -> {
            if (picker.getValue() != null && picker.getValue().id() != id) load(picker.getValue().id(), "");
        });
        var create = button("新建", "source-link", () -> editor(null));
        var rename = button("重命名", "source-link", () -> editor(view.current()));
        var delete = button("删除工作区", "source-more", () -> confirmDelete(view.current()));
        var controls = line(6, picker, create, rename, delete);
        if (panel.canManage()) {
            controls.getChildren().add(button("进入管理页", "source-link", () -> panel.manage(id)));
        }
        getChildren().add(controls);
        if (target != null) {
            var file = target;
            var name = fill("已选    " + file.fileName());
            name.setTooltip(new Tooltip(file.path().toString()));
            boolean already = view.members().stream().anyMatch(row -> row.file().path().equals(file.path()));
            var add = button(already ? "已在工作区" : "加入此工作区", "source-primary", () ->
                    save(() -> store.add(id, file) ? "已加入" : "已在工作区", id));
            add.setDisable(already);
            getChildren().add(line(10, name, add));
        }
        panel.message((notice.isEmpty() ? "" : notice + "   ·   ") + view.members().size()
                + " 份可用文件   ·   移出或删除工作区不会改动原件", false);
        panel.members(view.members(), target == null ? "右键点击查找结果，选择「加入工作区…」即可添加文件"
                        : "点击「加入此工作区」保存关联，原件保留在原来的位置",
                file -> save(() -> store.remove(id, file) ? "已移出，原件保留" : "已移出", id));
    }

    private void editor(Workspace before) {
        editing = true;
        var field = new TextField(before == null ? "" : before.name());
        field.setPromptText("工作区名称，例如「Java 课程设计」");
        field.setAccessibleText("工作区名称");
        field.setId("workspace-name");
        field.setMinWidth(0);
        HBox.setHgrow(field, Priority.ALWAYS);
        var rules = new TextField();
        rules.setPromptText("整理要求（可选，开启云端整理后随分类请求发送）");
        rules.setId("quick-instructions");
        var submit = button(before == null ? "新建工作区" : "保存名称", "source-primary", () -> {
            String value = field.getText();
            if (before == null) {
                String instructions = rules.getText();
                panel.run(() -> store.create(value,instructions), true, space -> load(space.id(), "已创建"), field::requestFocus);
            } else {
                save(() -> {
                    store.rename(before.id(), value);
                    return "已重命名";
                }, before.id());
            }
        });
        field.setOnAction(e -> submit.fire());
        var edit = line(10, field, submit);
        if (selected != null) edit.getChildren().add(cancel(selected.id()));
        getChildren().setAll(edit);
        if (before == null) getChildren().add(rules);
        panel.members(List.of(), "工作区只保存文件关联，同一份文件可以加入多个工作区。", null);
        if (target != null) panel.message("保存后可加入「" + target.fileName() + "」", false);
        else if (selected != null) panel.message("", false);
        field.requestFocus();
        field.selectAll();
    }

    private void confirmDelete(Workspace space) {
        editing = true;
        var cancel = cancel(space.id());
        var remove = button("确认删除", "source-delete", () -> save(() -> {
            store.delete(space.id());
            return "已删除工作区";
        }, 0));
        getChildren().setAll(line(10, fill("删除「" + space.name() + "」？"), cancel, remove));
        panel.message("这会清除该工作区内的所有关联，磁盘原件和其他工作区均会保留。", false);
        panel.members(List.of(), "删除工作区后无法撤销", null);
        cancel.requestFocus();
    }

    private void save(Callable<String> change, long id) {
        panel.run(change, true, notice -> load(id, notice), () -> {});
    }

    private Button cancel(long id) {
        return button("取消", "source-link", () -> load(id, ""));
    }

    private static Button button(String name, String style, Runnable action) {
        var button = new Button(name);
        button.getStyleClass().add(style);
        button.setMinWidth(USE_PREF_SIZE);
        button.setOnAction(e -> action.run());
        return button;
    }

    private static Label fill(String text) {
        var label = new Label(text);
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setTooltip(new Tooltip(text));
        HBox.setHgrow(label, Priority.ALWAYS);
        return label;
    }
}
