package org.findme.desktop;

import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import org.findme.service.SmartSession.Field;
import org.findme.service.SmartSession;

/** 展示智能搜索状态和可移除的条件。 */
final class SmartControls extends HBox {
    final ToggleButton toggle = new ToggleButton("智能");
    private final SmartSession session;

    SmartControls(SmartSession session) {
        super(6);
        this.session = session;
        session.onChange(this::render);
        setAlignment(Pos.CENTER_LEFT);
        getStyleClass().add("smart-strip");
        toggle.setAccessibleText("智能搜索");
        toggle.setId("smart-mode");
        toggle.setMinWidth(USE_PREF_SIZE);
        toggle.setTooltip(new Tooltip("智能搜索 · 按回车提交，输入时仅搜索本地"));
        visibleProperty().bind(toggle.selectedProperty());
        managedProperty().bind(visibleProperty());
    }

    private void render() {
        getChildren().clear();
        var note = new Label(session.message());
        note.getStyleClass().add("source-muted");
        getChildren().add(note);
        var plan = session.plan();
        if (plan == null) return;
        if (!plan.exclude().isEmpty()) chip("排除 " + String.join("、", plan.exclude()), Field.EXCLUDE);
        chip(plan.topic(), Field.TOPIC);
        chip(plan.purpose(), Field.PURPOSE);
        chip(plan.fileName().isEmpty() ? "" : "文件名 · " + plan.fileName(), Field.NAME);
        chip(plan.content().isEmpty() ? "" : "正文 · " + plan.content(), Field.CONTENT);
    }

    private void chip(String text, Field field) {
        if (text.isEmpty()) return;
        var chip = new Button(text + "  ×");
        chip.setMinWidth(0);
        chip.setMaxWidth(144);
        chip.setTooltip(new Tooltip("移除 " + text));
        chip.setOnAction(e -> session.remove(field));
        getChildren().add(chip);
    }
}
