package org.findme.desktop;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.access.SourceRules;

import java.io.File;
import java.nio.file.Path;
import java.util.function.BiConsumer;

/** 添加和编辑共用同一份授权表单。提交前不会调用扫描服务。 */
final class SourceForm extends BorderPane {
    private final TextField alias = new TextField();
    private final RadioButton metadata = new RadioButton("仅文件信息");
    private final RadioButton content = new RadioButton("文件信息及正文");
    private final CheckBox skip = new CheckBox("跳过常见开发目录");
    private final Button advanced = new Button();
    private final ComboBox<String> type = new ComboBox<>();
    private final TextField path = new TextField();
    private final VBox rows = new VBox(4);
    private final VBox panel = new VBox(9);
    private final ScrollPane scroll = new ScrollPane();
    private final Label error = new Label();
    private final SourceRules rules;

    SourceForm(Path root, String name, ScanSource existing,
               BiConsumer<String, ScanSource> onSave, Runnable cancel) {
        rules = new SourceRules(root, existing);
        getStyleClass().add("source-form");
        getStylesheets().add(getClass().getResource("source-form.css").toExternalForm());
        setPadding(new Insets(24));
        setTop(label(existing == null ? "添加来源" : "编辑来源", "form-title"));

        var folder = pathLabel(root);
        folder.setGraphic(Icon.line(Icon.FOLDER, 17));
        alias.setId("source-name");
        alias.setText(name);
        alias.setPromptText("给这个文件夹起个名字");
        alias.setAccessibleText("来源名称");
        var permissions = new ToggleGroup();
        metadata.setId("source-metadata");
        content.setId("source-content");
        metadata.setToggleGroup(permissions);
        content.setToggleGroup(permissions);
        if (existing != null && existing.level() == AccessLevel.CONTENT) content.setSelected(true);
        else metadata.setSelected(true);
        skip.setId("source-defaults");
        skip.setSelected(existing == null || existing.skipDefaultDirectories());

        var details = new VBox(14, folder,
                new VBox(6, label("来源名称", "form-heading"), alias),
                new VBox(8, label("访问权限", "form-heading"), new HBox(26, metadata, content),
                        label("包含所有子目录。正文授权允许索引 TXT、PDF、DOCX，手动查重时可读取该范围内所有普通文件。", "form-note")),
                new VBox(4, skip, label(".git、.idea、node_modules、target", "form-note")));
        details.setPadding(new Insets(1, 7, 6, 0));
        scroll.setContent(details);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(0);
        scroll.setPrefViewportHeight(294);
        setCenter(scroll);
        details.getChildren().add(ruleEditor(root));

        var back = new Button("取消");
        back.setId("source-cancel");
        back.setOnAction(event -> cancel.run());
        var save = new Button(existing == null ? "确认添加" : "保存修改");
        save.setId("source-save");
        save.getStyleClass().add("form-primary");
        save.setOnAction(event -> submit(onSave));
        error.getStyleClass().add("form-error");
        error.setWrapText(true);
        error.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(error, Priority.ALWAYS);
        var footer = new HBox(10, error, back, save);
        footer.getStyleClass().add("form-actions");
        footer.setAlignment(Pos.CENTER_RIGHT);
        setBottom(footer);
    }

    void focusName() {
        alias.requestFocus();
        alias.selectAll();
    }

    private VBox ruleEditor(Path root) {
        type.setId("source-rule-type");
        type.setAccessibleText("规则类型");
        type.getItems().addAll("排除文件夹", "排除文件", "仅文件信息", "允许正文");
        type.getSelectionModel().selectFirst();
        path.setId("source-rule-path");
        path.setPromptText("相对路径");
        path.setAccessibleText("规则路径");
        path.setMinWidth(60);
        HBox.setHgrow(path, Priority.ALWAYS);
        path.setOnAction(event -> addRule());
        var browse = new Button("浏览");
        browse.setOnAction(event -> browse(root));
        var add = new Button("添加");
        add.setId("source-rule-add");
        add.getStyleClass().add("form-link");
        add.setOnAction(event -> addRule());

        panel.getChildren().addAll(label("可单独设置子目录权限。排除项优先于授权。", "form-note"),
                new HBox(6, type, path, browse, add), rows);
        panel.setVisible(false);
        panel.managedProperty().bind(panel.visibleProperty());
        advanced.setId("source-advanced");
        advanced.getStyleClass().add("form-link");
        advanced.setOnAction(event -> {
            panel.setVisible(!panel.isVisible());
            scroll.setPrefViewportHeight(panel.isVisible() ? 455 : 294);
            updateSummary();
            if (panel.isVisible()) {
                Platform.runLater(() -> {
                    scroll.layout();
                    double overflow = scroll.getContent().getLayoutBounds().getHeight()
                            - scroll.getViewportBounds().getHeight();
                    if (overflow > 0) scroll.setVvalue(Math.min(1, advanced.getParent().getLayoutY() / overflow));
                });
            }
        });
        updateRows();
        return new VBox(6, advanced, panel);
    }

    private void browse(Path root) {
        try {
            File selected;
            if (type.getSelectionModel().getSelectedIndex() == 1) {
                var picker = new FileChooser();
                picker.setTitle("选择要排除的文件");
                picker.setInitialDirectory(root.toFile());
                selected = picker.showOpenDialog(getScene().getWindow());
            } else {
                var picker = new DirectoryChooser();
                picker.setTitle("选择来源内的子目录");
                picker.setInitialDirectory(root.toFile());
                selected = picker.showDialog(getScene().getWindow());
            }
            if (selected == null) return;
            if (!selected.toPath().startsWith(root) || selected.toPath().equals(root)) {
                error.setText("请在当前来源内选择。");
                return;
            }
            path.setText(root.relativize(selected.toPath()).toString());
            error.setText("");
        } catch (IllegalArgumentException e) {
            error.setText("目录暂时不可用，可手动输入相对路径。");
        }
    }

    private void addRule() {
        var access = switch (type.getSelectionModel().getSelectedIndex()) {
            case 2 -> AccessLevel.METADATA;
            case 3 -> AccessLevel.CONTENT;
            default -> AccessLevel.NONE;
        };
        try {
            rules.add(path.getText(), access);
            path.clear();
            error.setText("");
            updateRows();
        } catch (IllegalArgumentException ex) {
            error.setText(ex.getMessage());
        }
    }

    private void updateRows() {
        rows.getChildren().clear();
        rules.entries().forEach((relative, access) -> {
            var location = pathLabel(relative);
            HBox.setHgrow(location, Priority.ALWAYS);
            var mode = switch (access) {
                case NONE -> "排除";
                case METADATA -> "仅文件信息";
                case CONTENT -> "允许正文";
            };
            var remove = new Button("移除");
            remove.setAccessibleText("移除规则 " + relative);
            remove.setOnAction(event -> {
                rules.remove(relative);
                error.setText("");
                updateRows();
            });
            var badge = label(mode, "form-rule");
            badge.setMinWidth(USE_PREF_SIZE);
            var row = new HBox(10, location, badge, remove);
            row.setAlignment(Pos.CENTER_LEFT);
            rows.getChildren().add(row);
        });
        updateSummary();
    }

    private void updateSummary() {
        int count = rules.entries().size();
        boolean hasContent = rules.entries().containsValue(AccessLevel.CONTENT);
        advanced.setText("排除与子目录权限" + (count > 0 ? "  ·  " + count + " 条" : "")
                + (hasContent ? "  ·  含正文授权" : ""));
        advanced.setGraphic(Icon.line(panel.isVisible() ? "M5 9l7 7 7-7" : "M9 5l7 7-7 7", 14));
    }

    private void submit(BiConsumer<String, ScanSource> onSave) {
        String name = alias.getText().strip();
        if (name.isBlank() || name.contains("/") || name.contains("\\")) {
            error.setText("请填写名称，不能含有斜杠。");
            scroll.setVvalue(0);
            alias.requestFocus();
            return;
        }
        if (!path.getText().isBlank()) {
            error.setText("请先添加或清空未保存的规则。");
            if (!panel.isVisible()) advanced.fire();
            path.requestFocus();
            return;
        }
        error.setText("");
        onSave.accept(name, rules.build(content.isSelected() ? AccessLevel.CONTENT : AccessLevel.METADATA,
                skip.isSelected()));
    }

    private static Label label(String text, String style) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        label.setWrapText(true);
        return label;
    }

    private static Label pathLabel(Path path) {
        var label = label(path.toString(), "form-path");
        label.setWrapText(false);
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
        label.setTooltip(new Tooltip(path.toString()));
        return label;
    }
}
