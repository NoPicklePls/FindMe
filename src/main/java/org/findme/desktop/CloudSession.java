package org.findme.desktop;

import org.findme.AppPaths;
import org.findme.ai.CloudAssistant;
import org.findme.ai.CloudModel;
import org.findme.ai.FilingModel;
import org.findme.desktop.AiPreferences.Options;

import java.io.IOException;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/** 总开关暂停会话但保留单项选择。密钥只交给模型和 Windows 凭据管理器。 */
final class CloudSession implements AutoCloseable {
    final FilingQueue filing = new FilingQueue();
    private final CloudAssistant assistant = new CloudAssistant();
    private final AiPreferences preferences = new AiPreferences(AppPaths.LIBRARY.resolve("ai.properties"));
    private final BiFunction<String, String, CloudModel> factory;
    private final Consumer<String> search;
    private Runnable cancelSearch = () -> {};
    private Options options = new Options("deepseek-flash", false, false, false, false, false, false);
    private String key = "";
    private String warning = "";
    private boolean verified;

    CloudSession(BiFunction<String, String, CloudModel> factory, Consumer<String> search) {
        this.factory = factory;
        this.search = search;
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

    Options options() { return options; }
    boolean hasKey() { return !key.isBlank(); }
    String warning() { return warning; }
    boolean verified() { return verified; }
    void onSettingsChanged(Runnable action) { cancelSearch = action; }
    void submit(String text) { search.accept(text); }
    boolean enabled() { return options.enabled() && options.search() && hasKey(); }
    boolean reviewEnabled() { return enabled() && options.review(); }
    CloudAssistant assistant() { return assistant; }
    Optional<CloudAssistant.SearchProposal> suggest(String text) throws IOException, InterruptedException {
        return assistant.suggestSearch(text);
    }

    private void configure(CloudModel model) {
        cancelSearch.run();
        filing.configure(options.enabled() && options.filing() && model != null
                ? new FilingModel(model, options.content()) : null);
        if (enabled() && model != null) assistant.enable(model, false, options.review());
        else assistant.disable();
    }

    // 用独立会话检测。只有成功且未取消才提交新密钥。
    boolean test(String model, String secret) throws IOException, InterruptedException {
        var probe = new CloudAssistant();
        probe.enable(factory.apply(model, secret.isEmpty() ? key : secret), false);
        return probe.suggestSearch("查找文件名包含测试的 PDF 文件").isPresent();
    }

    boolean update(Options next) { return save(next, key, false); }
    boolean forget() { return save(options.cleared(), "", false); }
    boolean replaceKey(String replacement, boolean remember) {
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
