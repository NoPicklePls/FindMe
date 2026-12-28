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

/** 云端模型、Windows 凭据与文件相关授权分开管理。 */
final class CloudPanel extends StackPane implements AutoCloseable {
    final FilingQueue filing = new FilingQueue();
    private boolean filingContent;
    private final CloudAssistant assistant = new CloudAssistant();
    private final BiFunction<String, String, CloudModel> factory;
    private final Consumer<String> search;
    private boolean authorized;
    private final Runnable focusHome;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform()
            .daemon().name("findme-cloud").factory());
    private final Label status = label("", "source-muted");
    private final AiPreferences preferences = new AiPreferences(org.findme.AppPaths.LIBRARY.resolve("ai.properties"));
    private String currentKey = "";
    private boolean remembered, permissions;
    private String warning = "";
    private Runnable cancelSearch = () -> {};

    void onSettingsChanged(Runnable action) { cancelSearch = action; }
    private String modelName = "deepseek-flash";
    private boolean metadata;
    private boolean review;
    private Future<?> pending;
    private long generation;

    CloudPanel(BiFunction<String, String, CloudModel> factory, Consumer<String> search, Runnable focusHome) {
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
        try {
            var options = preferences.load();
            modelName = options.model();
            remembered = options.remember();
            permissions = options.permissions();
            if (remembered) {
                currentKey = preferences.key();
                if (currentKey.isBlank()) warning = "未找到已保存的密钥，请重新输入。";
            }
            apply(options, currentKey.isBlank() ? null : factory.apply(modelName,currentKey));
        } catch (IOException | RuntimeException | LinkageError ex) {
            currentKey = "";
            warning = "无法恢复 AI 配置，当前保持离线。请检查 Windows 凭据或重新配置。";
        }
    }

    private void apply(AiPreferences.Options options, CloudModel model) {
        cancelSearch.run();
        modelName = options.model();
        remembered = options.remember();
        permissions = options.permissions();
        authorized = options.search();
        review = authorized && options.review();
        metadata = options.filing();
        filingContent = metadata && options.content();
        filing.configure(metadata && model != null ? new org.findme.ai.FilingModel(model,filingContent) : null);
        if (authorized && model != null) assistant.enable(model,false,review);
        else assistant.disable();
    }

    private boolean persist(AiPreferences.Options options, String secret) {
        try {
            preferences.save(options,secret,remembered);
            warning = "";
            return true;
        } catch (IOException | RuntimeException | LinkageError ex) {
            // 撤销操作不能因配置目录只读而让本次会话继续联网。
            apply(new AiPreferences.Options(modelName,remembered,permissions,false,false,false,false),null);
            warning = "本次已停用 AI，设置保存失败。重启前请检查目录和 Windows 凭据。";
            status.setText(warning);
            return false;
        }
    }

    void settings() {
        var model = new ComboBox<String>();
        model.setId("ai-model");
        model.setAccessibleText("DeepSeek 模型");
        model.getItems().addAll("deepseek-flash", "deepseek-v4-pro");
        model.setValue(modelName);
        model.setMaxWidth(Double.MAX_VALUE);
        var key = new PasswordField();
        key.setId("ai-key");
        key.setAccessibleText("DeepSeek API Key");
        key.setPromptText(currentKey.isBlank() ? "输入 DeepSeek API Key"
                : remembered ? "已保存到 Windows · 留空沿用" : "仅本次运行 · 留空沿用");
        var remember = new CheckBox("在此设备上记住密钥");
        remember.setId("ai-remember");
        remember.setSelected(remembered);
        remember.setTooltip(new Tooltip("使用 Windows 凭据管理器。取消勾选并保存会删除已保存的密钥。"));
        var grants = new CheckBox("记住文件分析和整理授权");
        grants.setId("ai-permissions");
        grants.setSelected(permissions);
        grants.setTooltip(new Tooltip("不勾选时，候选分析、工作区整理和正文补充授权仅本次有效。"));
        var allow = new CheckBox("启用云端智能搜索");
        allow.setId("ai-enabled");
        allow.setSelected(authorized);
        var info = label("提交时发送查询文字，输入时不发送。", "source-muted");
        var deep = new CheckBox("允许云端分析候选文件");
        deep.setId("ai-review");
        deep.setSelected(review);
        deep.disableProperty().bind(allow.selectedProperty().not());
        var notice = label("每次最多 3 次请求，发送最多 15 份文件的名称、末级目录和已授权正文片段（每份最多 400 字）。脱敏仍可能遗漏隐私。", "source-muted");
        var consent = new CheckBox("允许工作区云端整理与新增文件自动分类");
        consent.setId("ai-metadata");
        consent.setSelected(metadata);
        var privacy = label("发送文件名、格式、大小、修改时间、分类和整理要求。批量处理可能多次计费，脱敏可能遗漏隐私。", "source-muted");
        var extra = new CheckBox("难以判断时允许补充末级子目录与授权正文（最多 400 字）");
        extra.setId("ai-filing-content");
        extra.setSelected(filingContent);
        extra.disableProperty().bind(consent.selectedProperty().not());
        var test = button("测试连接", "source-link");
        var save = button("保存设置", "source-primary");
        var cancel = button("取消", "source-link");
        cancel.setOnAction(e -> dismiss());
        var disable = button("关闭 AI", "source-link");
        var forget = button("删除密钥", "source-link");
        forget.setId("ai-forget");
        disable.setOnAction(e -> {
            var off = new AiPreferences.Options(modelName, remembered, permissions, false,false,false,false);
            if (!persist(off,"")) return;
            apply(off,null);
            key.clear();
            dismiss();
        });
        forget.setOnAction(e -> {
            var off = new AiPreferences.Options(modelName,false,false,false,false,false,false);
            if (!persist(off,"")) return;
            currentKey = "";
            apply(off,null);
            key.clear();
            dismiss();
        });
        disable.setVisible(authorized || metadata);
        disable.managedProperty().bind(disable.visibleProperty());
        forget.setVisible(remembered || !currentKey.isBlank());
        forget.managedProperty().bind(forget.visibleProperty());
        var form = new VBox(3, model, key, new HBox(20,remember,grants),
                allow, info, deep, notice, consent, privacy, extra);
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
                    form, test, save, disable, forget);
        });
        save.setOnAction(e -> {
            var candidate = candidate(model.getValue(), key);
            if (candidate == null) return;
            String secret = key.getText().isBlank() ? currentKey : key.getText().strip();
            var options = new AiPreferences.Options(model.getValue(),remember.isSelected(),grants.isSelected(),
                    allow.isSelected(),deep.isSelected(),consent.isSelected(),extra.isSelected());
            if (!persist(options,secret)) return;
            currentKey = secret;
            apply(options,candidate);
            key.clear();
            dismiss();
        });
        present("AI 设置", form, row(test, disable, forget, spacer(), cancel, save));
        clear.run();
        if (!warning.isBlank()) status.setText(warning);
        key.requestFocus();
    }

    private CloudModel candidate(String model, PasswordField key) {
        String secret = key.getText().isBlank() ? currentKey : key.getText().strip();
        if (secret.isBlank()) {
            status.setText("请填写所选模型的 API Key");
            return null;
        }
        try {
            return factory.apply(model, secret);
        } catch (IllegalArgumentException e) {
            status.setText("请检查模型名称和 API Key 格式");
            return null;
        }
    }

    void submit(String text) { search.accept(text); }

    boolean reviewEnabled() { return enabled() && review; }
    CloudAssistant assistant() { return assistant; }

    boolean enabled() { return authorized && !currentKey.isBlank(); }

    Optional<SearchProposal> suggest(String text) throws IOException, InterruptedException {
        return assistant.suggestSearch(text);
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
        var card = new VBox(8, label(title, "heading"), form, status, buttons);
        card.getStyleClass().addAll("source-panel", "cloud-card");
        card.setMaxSize(580, USE_PREF_SIZE);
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
        filing.close();
        assistant.disable();
        currentKey = "";
        dismiss();
        worker.shutdownNow();
    }
}
