package org.findme.desktop;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import org.findme.ai.CloudAssistant;
import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.ai.CloudModel;

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/** 会话级配置。只有测试按钮和确认发送按钮能发起模型请求。 */
final class CloudPanel extends StackPane implements AutoCloseable {
    private final CloudAssistant assistant = new CloudAssistant();
    private final BiFunction<String, String, CloudModel> factory;
    private final Consumer<SearchProposal> search;
    private final Runnable focusHome;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform()
            .daemon().name("findme-cloud").factory());
    private final Label status = label("", "source-muted");
    private CloudModel saved;
    private String modelName = "deepseek-flash";
    private boolean metadata;
    private Future<?> pending;
    private long generation;

    CloudPanel(BiFunction<String, String, CloudModel> factory, Consumer<SearchProposal> search, Runnable focusHome) {
        this.factory = factory;
        this.search = search;
        this.focusHome = focusHome;
        getStyleClass().add("source-overlay");
        setVisible(false);
        managedProperty().bind(visibleProperty());
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) { dismiss(); e.consume(); }
        });
        setOnMouseClicked(e -> { if (e.getTarget() == this) dismiss(); });
        status.setId("ai-status");
        status.setMinHeight(20);
    }

    void settings(String query) {
        var model = new ComboBox<String>();
        model.setId("ai-model");
        model.setAccessibleText("DeepSeek 模型");
        model.getItems().addAll("deepseek-flash", "deepseek-v4-pro");
        model.setValue(modelName);
        model.setMaxWidth(Double.MAX_VALUE);
        var key = new PasswordField();
        key.setId("ai-key");
        key.setAccessibleText("DeepSeek API Key");
        key.setPromptText(saved == null ? "输入 DeepSeek API Key" : "已配置 · 留空沿用当前模型的密钥");
        var consent = new CheckBox("允许自动分类使用文件属性");
        consent.setId("ai-metadata");
        consent.setSelected(metadata);
        var privacy = label("包括文件名、扩展名、大小、修改时间和候选分类。"
                + "本版仅保存授权选择，尚不会自动发送文件属性。", "source-muted");
        var test = button("测试连接", "source-link");
        var save = button(query.isEmpty() ? "保存设置" : "保存并继续", "source-primary");
        var cancel = button("取消", "source-link");
        cancel.setOnAction(e -> dismiss());
        var disable = button("关闭 AI", "source-link");
        disable.setOnAction(e -> {
            assistant.disable();
            saved = null;
            metadata = false;
            key.clear();
            dismiss();
        });
        disable.setVisible(saved != null);
        disable.managedProperty().bind(disable.visibleProperty());
        var form = new VBox(10, label("DeepSeek  ·  模型", "source-name"), model, key,
                label("密钥和授权仅在本次运行有效，完全退出后清除。", "source-muted"),
                consent, privacy);
        Runnable clear = () -> status.setText("测试只发送固定示例，可能产生 API 费用。");
        model.setOnAction(e -> clear.run());
        key.textProperty().addListener((o, old, value) -> clear.run());
        test.setOnAction(e -> {
            var candidate = candidate(model.getValue(), key);
            if (candidate == null) return;
            var probe = new CloudAssistant();
            probe.enable(candidate, false);
            run(() -> probe.suggestSearch("查找文件名包含测试的 PDF 文件"),
                    response -> status.setText(response.isPresent() ? "连接成功，已收到有效搜索条件" : "模型未返回搜索条件"),
                    form, test, save);
        });
        save.setOnAction(e -> {
            var candidate = candidate(model.getValue(), key);
            if (candidate == null) return;
            modelName = model.getValue();
            saved = candidate;
            metadata = consent.isSelected();
            assistant.enable(saved, metadata);
            key.clear();
            if (query.isEmpty()) dismiss();
            else confirm(query);
        });
        var title = query.isEmpty() || saved != null ? "AI 设置" : "先配置云端搜索";
        var actions = row(test, disable, spacer(), cancel, save);
        if (!query.isEmpty()) actions.getChildren().add(0, manual());
        present(title, form, actions);
        clear.run();
        key.requestFocus();
    }

    private CloudModel candidate(String model, PasswordField key) {
        if (key.getText().isBlank() && saved != null && model.equals(modelName)) return saved;
        if (key.getText().isBlank()) {
            status.setText("请填写所选模型的 API Key");
            return null;
        }
        try {
            return factory.apply(model, key.getText().strip());
        } catch (IllegalArgumentException e) {
            status.setText("请检查模型名称和 API Key 格式");
            return null;
        }
    }

    void confirm(String query) {
        if (saved == null) { settings(query); return; }
        var preview = new TextArea(query);
        preview.setEditable(false);
        preview.setWrapText(true);
        preview.setPrefRowCount(4);
        preview.setAccessibleText("待发送的搜索需求");
        var submit = button("确认发送", "source-primary");
        var cancel = button("取消", "source-link");
        cancel.setOnAction(e -> dismiss());
        var settings = button("AI 设置", "source-link");
        settings.setOnAction(e -> settings(query));
        var body = new VBox(10, label("DeepSeek  ·  " + modelName, "source-name"), preview,
                label("仅发送上方文字，请检查是否含敏感信息。文件内容和检索结果留在本机。", "source-muted"));
        submit.setOnAction(e -> run(() -> assistant.suggestSearch(query), response -> {
            if (response.isEmpty()) {
                status.setText("暂时只能查找文件，请换个说法或直接使用本地搜索。");
                return;
            }
            dismiss();
            search.accept(response.get());
        }, submit, settings));
        present("确认云端搜索", body, row(manual(), settings, spacer(), cancel, submit));
        if (query.length() > 1000) {
            status.setText("搜索需求请控制在 1000 个字符以内");
            submit.setDisable(true);
        }
        cancel.requestFocus();
    }

    private Button manual() {
        var manual = button("本地查找", "source-link");
        manual.setOnAction(e -> { dismiss(); search.accept(null); });
        return manual;
    }

    private void run(Callable<Optional<SearchProposal>> operation, Consumer<Optional<SearchProposal>> accept,
                     Node... locked) {
        if (pending != null) return;
        long ticket = ++generation;
        for (var control : locked) control.setDisable(true);
        status.setText("正在请求 DeepSeek…");
        pending = worker.submit(() -> {
            try {
                var result = operation.call();
                finish(ticket, locked, () -> accept.accept(result));
            } catch (Exception error) {
                String message = error instanceof IOException ? error.getMessage() : "请求未完成，可重试或使用本地查找";
                finish(ticket, locked, () -> status.setText(message));
            }
        });
    }

    private void finish(long ticket, Node[] controls, Runnable action) {
        Platform.runLater(() -> {
            if (ticket != generation) return;
            pending = null;
            for (var control : controls) control.setDisable(false);
            status.setText("");
            action.run();
        });
    }

    private void present(String title, VBox form, HBox buttons) {
        status.setText("");
        var card = new VBox(15, label(title, "heading"), form, status, buttons);
        card.getStyleClass().addAll("source-panel", "cloud-card");
        card.setMaxSize(492, USE_PREF_SIZE);
        getChildren().setAll(card);
        setVisible(true);
    }

    private static HBox row(Node... nodes) {
        var row = new HBox(4, nodes);
        row.setAlignment(Pos.CENTER_RIGHT);
        return row;
    }

    private static Region spacer() {
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private static Button button(String text, String style) {
        var button = new Button(text);
        button.getStyleClass().add(style);
        button.setMinWidth(USE_PREF_SIZE);
        return button;
    }

    private static Label label(String text, String style) {
        var label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().add(style);
        return label;
    }

    private void dismiss() {
        generation++;
        if (pending != null) pending.cancel(true);
        pending = null;
        setVisible(false);
        getChildren().clear();
        focusHome.run();
    }

    @Override public void close() {
        assistant.disable();
        saved = null;
        dismiss();
        worker.shutdownNow();
    }
}
