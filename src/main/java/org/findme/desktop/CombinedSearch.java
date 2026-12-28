package org.findme.desktop;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.search.SearchFilter;

import java.util.List;

/** 模型只填一次表，随后所有编辑都只查询本地索引。 */
final class CombinedSearch extends VBox {
    private final TextField name = field("文件名", "ai-name");
    private final TextField body = field("正文", "ai-content");
    private final TextField type = field("扩展名", "ai-type");
    private final TextField days = field("最近天数", "ai-days");

    CombinedSearch(Runnable change, Runnable reset) {
        super(8);
        setVisible(false);
        managedProperty().bind(visibleProperty());
        getStyleClass().add("combined");
        setMinWidth(0);
        var first = new HBox(9, new Label("文件名"), name, new Label("正文"), body);
        first.setAlignment(Pos.CENTER_LEFT);
        var back = new Button("普通搜索");
        back.getStyleClass().add("source-link");
        back.setOnAction(e -> reset.run());
        var second = new HBox(9, new Label("扩展名"), type, new Label("最近"), days, new Label("天"), back);
        second.setAlignment(Pos.CENTER_LEFT);
        for (var line : List.of(first, second)) {
            for (var child : line.getChildren()) {
                if (child instanceof javafx.scene.control.Labeled label) label.setMinWidth(USE_PREF_SIZE);
            }
        }
        getChildren().addAll(first, second);
        for (var box : List.of(name, body, type, days)) {
            box.textProperty().addListener((o, old, value) -> change.run());
        }
    }

    private static TextField field(String label, String id) {
        var field = new TextField();
        field.setId(id);
        field.setAccessibleText(label);
        field.setPromptText("不限");
        field.setMinWidth(0);
        HBox.setHgrow(field, Priority.ALWAYS);
        return field;
    }

    void fill(SearchProposal proposal) {
        name.setText(proposal.fileName());
        body.setText(proposal.content());
        type.setText(proposal.extension());
        days.setText(proposal.modifiedWithinDays() == 0 ? "" : Integer.toString(proposal.modifiedWithinDays()));
        setVisible(true);
    }

    void focusInput() {
        var field = name.getText().isBlank() ? body : name;
        field.requestFocus();
        field.selectAll();
    }

    boolean hasBody() { return !body.getText().isBlank(); }
    String text() { return (hasBody() ? body : name).getText().strip(); }
    String requiredName() { return hasBody() ? name.getText().strip() : ""; }

    SearchFilter filter() {
        String ext = type.getText().strip().replaceFirst("^\\.", "");
        String value = days.getText().strip();
        if (!ext.matches("[\\p{L}\\p{N}_+-]{0,32}") || (!type.getText().isBlank() && ext.isEmpty())) {
            throw new IllegalArgumentException("请输入一种扩展名，例如 pdf");
        }
        if (!value.isEmpty() && (!value.matches("[0-9]{1,5}") || Integer.parseInt(value) > 36500 || Integer.parseInt(value) == 0)) {
            throw new IllegalArgumentException("请输入 1 至 36500 的天数，留空表示不限");
        }
        return SearchFilters.range(ext, value.isBlank() ? 0 : Integer.parseInt(value), 0);
    }
}
