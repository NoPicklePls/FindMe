package org.findme.desktop;

import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.findme.service.AiPreferences.Options;
import org.findme.service.CloudSession;

import java.util.concurrent.FutureTask;

import static org.findme.desktop.SettingsPanel.*;

/** 常用设置即时保存。授权和编辑密钥分别在下一级页面确认。 */
final class AiSettings {
    private final SettingsPanel panel;
    private final CloudSession cloud;
    private FutureTask<Boolean> probe;
    private PasswordField editing;
    private FadeTransition expansion;

    AiSettings(SettingsPanel panel, CloudSession cloud) {
        this.panel = panel;
        this.cloud = cloud;
    }

    void main() {
        cancel();
        var o = cloud.options();
        var details = new VBox(14);
        var status = label(connection(o.enabled()), "settings-hint");
        var power = toggle("ai-power", "启用 AI 助手", o.enabled(), on -> {
            if (!cloud.update(cloud.options().power(on))) { main(); return; }
            status.setText(connection(on));
            showDetails(details, on);
        });
        var header = line("启用 AI 助手", status, power);
        showDetails(details, o.enabled());
        var warning = label(cloud.warning(), "settings-warning");
        warning.setManaged(!cloud.warning().isEmpty());
        var privacy = action("数据与隐私", this::privacy);
        privacy.setId("ai-privacy");
        privacy.setGraphic(Icon.line("M9 5l7 7-7 7", 14));
        privacy.setContentDisplay(ContentDisplay.RIGHT);
        panel.page("AI 助手", false, group(header), warning, details, privacy);
    }

    private String connection(boolean on) {
        if (!on) return "已关闭，仍可使用本地搜索";
        if (!cloud.hasKey()) return "添加密钥后即可使用 DeepSeek";
        return cloud.verified() ? "DeepSeek 连接成功" : "已配置 DeepSeek";
    }

    private void showDetails(VBox details, boolean on) {
        if (expansion != null) expansion.stop();
        if (!on) {
            if (details.getChildren().isEmpty()) {
                details.setManaged(false);
                details.setVisible(false);
                return;
            }
            details.setDisable(true);
            expansion = new FadeTransition(Duration.millis(155), details);
            expansion.setToValue(0);
            expansion.setOnFinished(e -> {
                details.getChildren().clear();
                details.setManaged(false);
                details.setVisible(false);
            });
            expansion.play();
            return;
        }
        details.setManaged(true);
        details.setVisible(true);
        details.setDisable(false);
        details.getChildren().clear();
        var o = cloud.options();
        var model = new ComboBox<String>();
        model.setId("ai-model");
        model.setAccessibleText("模型");
        model.getItems().addAll("DeepSeek Flash", "DeepSeek V4 Pro");
        model.getSelectionModel().select(o.model().equals("deepseek-flash") ? 0 : 1);
        model.setOnAction(e -> {
            String name = model.getSelectionModel().getSelectedIndex() == 0 ? "deepseek-flash" : "deepseek-v4-pro";
            cloud.update(cloud.options().connection(name, cloud.options().remember()));
            main();
        });
        var edit = action(cloud.hasKey() ? "修改" : "添加密钥", this::editKey);
        edit.setId("ai-edit");
        var key = label(cloud.hasKey() ? "••••••••" : "", "settings-hint");
        var connection = group(row("模型", null, model), row("API 密钥", null, key, edit));
        var search = toggle("ai-enabled", "智能搜索", o.search(), enable -> {
            if (enable) consent(true);
            else update(cloud.options().search(false, false));
        });
        var filing = toggle("ai-metadata", "智能整理", o.filing(), enable -> {
            if (enable) consent(false);
            else update(cloud.options().filing(false, false));
        });
        var features = group(row("智能搜索", o.search() && !o.review() ? "仅发送搜索词，由本地匹配文件" : "理解你的描述，推荐相关文件", search),
                row("智能整理", "按工作区的整理要求自动分类", filing));
        features.setDisable(!cloud.hasKey());
        details.getChildren().addAll(connection, features);
        expansion = new FadeTransition(Duration.millis(220), details);
        expansion.setFromValue(0);
        expansion.setToValue(1);
        expansion.play();
    }

    private void update(Options next) {
        cloud.update(next);
        main();
    }

    private void consent(boolean search) {
        var o = cloud.options();
        var info = label(search
                ? "提交时向 DeepSeek 发送搜索词。允许分析文件后，还会发送候选文件名、末级目录和已授权的正文片段，每份最多 400 字。"
                : "向 DeepSeek 发送文件名、格式、大小、修改时间、分类和整理要求，用于工作区分类。默认不发送正文。",
                "settings-text");
        var note = label("选择会保存在本机。云端请求可能计费，脱敏可能遗漏敏感信息。", "settings-hint");
        var actions = new HBox(10, action("取消", this::main));
        actions.setAlignment(Pos.CENTER_RIGHT);
        if (search) actions.getChildren().add(action("仅发送搜索词", () -> update(o.search(true, false))));
        actions.getChildren().add(primary(search ? "允许分析文件" : "开启智能整理",
                () -> update(search ? o.search(true, true) : o.filing(true, false))));
        panel.page(search ? "智能搜索" : "智能整理", true, group(info, note), actions);
    }

    private void privacy() {
        var o = cloud.options();
        var review = toggle("ai-review", "搜索时分析文件", o.review(), on -> {
            if (on) consent(true);
            else if (!cloud.update(cloud.options().search(true, false))) main();
        });
        review.setDisable(!o.search());
        var extra = toggle("ai-filing-content", "整理时补充正文", o.content(), on -> {
            if (!cloud.update(cloud.options().filing(true, on))) main();
        });
        extra.setDisable(!o.filing());
        var grants = group(row("搜索时分析文件", "发送文件名、末级目录和已授权的命中片段", review),
                row("整理时补充正文", "难以归类时发送末级目录和已授权的正文片段", extra));
        var info = label("每份片段最多 400 字。搜索最多分析 15 份文件，每次最多 3 次请求。整理每份文件最多请求 2 次。脱敏可能遗漏隐私，云端请求可能计费。", "settings-hint");
        var note = label("授权保存在本机。关闭对应功能会撤销该项授权，关闭总开关仅暂停使用。", "settings-hint");
        var delete = action("删除密钥", this::confirmDelete);
        delete.setManaged(cloud.hasKey() || o.remember());
        delete.setVisible(delete.isManaged());
        panel.page("数据与隐私", true, grants, info, note, delete);
    }

    private void editKey() {
        var key = new PasswordField();
        editing = key;
        key.setId("ai-key");
        key.setPromptText(cloud.hasKey() ? "留空沿用当前密钥" : "输入 DeepSeek API Key");
        key.setAccessibleText("DeepSeek API Key");
        var remember = toggle("ai-remember", "在此设备上记住密钥", cloud.options().remember(), null);
        var status = label("", "settings-warning");
        status.setId("ai-status");
        var fields = group(key, row("在此设备上记住密钥", "使用 Windows 凭据管理器，关闭会移除已存密钥", remember));
        var save = new Button("验证并保存");
        save.getStyleClass().addAll("settings-action", "settings-primary");
        save.setId("ai-save");
        save.setOnAction(e -> {
            var secret = key.getText().strip();
            if (secret.isEmpty() && !cloud.hasKey()) { status.setText("请先输入密钥。"); return; }
            var model = cloud.options().model();
            fields.setDisable(true);
            save.setDisable(true);
            status.setText("正在验证密钥…");
            probe = new FutureTask<>(() -> cloud.test(model, secret)) {
                @Override protected void done() {
                    Platform.runLater(() -> {
                        if (probe != this) return;
                        probe = null;
                        fields.setDisable(false);
                        save.setDisable(false);
                        try {
                            if (!get()) { status.setText("未收到有效结果，请重试。"); return; }
                            cloud.replaceKey(secret, remember.isSelected());
                            main();
                        } catch (Exception ex) {
                            status.setText("验证失败，未保存更改。请检查密钥、模型和网络。");
                        }
                    });
                }
            };
            Thread.ofVirtual().name("findme-key-test").start(probe);
        });
        key.setOnAction(e -> save.fire());
        var actions = new HBox(10);
        actions.setAlignment(Pos.CENTER_RIGHT);
        if (cloud.hasKey() || cloud.options().remember()) {
            var forget = action("删除密钥", this::confirmDelete);
            forget.setId("ai-forget");
            actions.getChildren().add(forget);
        }
        actions.getChildren().addAll(action("取消", this::main), save);
        panel.page("API 密钥", true, fields,
                label("验证时仅发送固定的测试语句，可能产生少量费用。", "settings-hint"), status, actions);
        key.requestFocus();
    }

    private void confirmDelete() {
        cancel();
        var buttons = new HBox(10, action("取消", this::main),
                primary("确认删除", () -> { cloud.forget(); main(); }));
        buttons.setAlignment(Pos.CENTER_RIGHT);
        panel.page("删除密钥", true, label("将清除当前文件库的设备凭据，同时关闭 AI 助手并撤销文件授权。", "settings-text"), buttons);
    }

    private static Button primary(String text, Runnable action) {
        var button = action(text, action);
        button.getStyleClass().add("settings-primary");
        return button;
    }

    void cancel() {
        if (expansion != null) {
            expansion.stop();
            expansion = null;
        }
        if (probe != null) probe.cancel(true);
        probe = null;
        if (editing != null) editing.clear();
        editing = null;
    }
}
