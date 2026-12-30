package org.findme.service;

import org.findme.ai.CloudAssistant;
import org.findme.ai.CloudModel;
import org.findme.ai.FilingModel;
import org.findme.service.AiPreferences.Options;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;

/** 总开关暂停会话但保留单项选择。密钥只交给模型和 Windows 凭据管理器。 */
public final class CloudSession implements AutoCloseable {
    private final FilingQueue filing;
    private final CloudAssistant assistant = new CloudAssistant();
    private final AiPreferences preferences;
    private final BiFunction<String, String, CloudModel> factory;
    private Runnable cancelSearch = () -> {};
    private Options options = new Options("deepseek-flash", false, false, false, false, false, false);
    private String key = "";
    private String warning = "";
    private boolean verified;

    public CloudSession(BiFunction<String, String, CloudModel> factory, Path file, Executor dispatch) {
        filing = new FilingQueue(dispatch);
        preferences = new AiPreferences(file);
        this.factory = factory;
        try {
            options = preferences.load();
            if (options.remember()) {
                key = preferences.key();
                if (key.isBlank()) warning = "未找到已保存的密钥，请重新输入。";
            }
            configure(hasKey() ? factory.apply(options.model(), key) : null);
        } catch (IOException | RuntimeException | LinkageError ex) {
            key = "";
            warning = "无法恢复 AI 配置，请检查 Windows 凭据或重新配置。";
        }
    }

    public Options options() { return options; }
    public boolean hasKey() { return !key.isBlank(); }
    public String warning() { return warning; }
    public boolean verified() { return verified; }
    public void onSettingsChanged(Runnable action) { cancelSearch = action; }
    public FilingQueue filing() { return filing; }
    private boolean enabled() { return options.enabled() && options.search() && hasKey(); }
    public CloudAssistant assistant() { return assistant; }

    private void configure(CloudModel model) {
        cancelSearch.run();
        filing.configure(options.enabled() && options.filing() && model != null
                ? new FilingModel(model, options.content()) : null);
        if (enabled() && model != null) assistant.enable(model, false, options.review());
        else assistant.disable();
    }

    // 用独立会话检测。只有成功且未取消才提交新密钥。
    public boolean test(String model, String secret) throws IOException, InterruptedException {
        var probe = new CloudAssistant();
        probe.enable(factory.apply(model, secret.isEmpty() ? key : secret), false);
        return probe.suggestSearch("查找文件名包含测试的 PDF 文件").isPresent();
    }

    public boolean update(Options next) { return save(next, key, false); }
    public boolean forget() { return save(options.cleared(), "", false); }
    public boolean replaceKey(String replacement, boolean remember) {
        return save(options.connection(options.model(), remember), replacement.isEmpty() ? key : replacement, true);
    }

    private boolean save(Options next, String secret, boolean tested) {
        try {
            var model = secret.isEmpty() ? null : factory.apply(next.model(), secret);
            preferences.save(next, tested ? secret : "", options.remember());
            verified = tested || (verified && !secret.isEmpty() && next.model().equals(options.model()));
            options = next;
            key = secret;
            configure(model);
            warning = "";
            return true;
        } catch (IOException | RuntimeException | LinkageError ex) {
            options = options.power(false);
            configure(null);
            warning = "本次已停用 AI。未能保存设置，请检查数据目录和 Windows 凭据。";
            return false;
        }
    }

    @Override public void close() {
        filing.close();
        assistant.disable();
        key = "";
    }
}
