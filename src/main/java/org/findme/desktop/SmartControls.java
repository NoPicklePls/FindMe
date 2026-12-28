package org.findme.desktop;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import org.findme.ai.CloudAssistant.SearchProposal;

import java.util.List;
import org.findme.desktop.LibrarySearch.Result;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** 模式切换、输入、编辑标签都不发送文本。只有主动提交才能启动一次搜索流程。 */
final class SmartControls extends HBox implements AutoCloseable {
    final ToggleButton toggle = new ToggleButton("智能");
    private final CloudSession cloud;
    private final Consumer<SearchProposal> apply;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("findme-expand").factory());
    private Future<?> pending;
    private volatile long generation;
    private boolean awaiting;
    private SearchProposal plan;
    private String message = "";
    private String submittedText = "";

    SmartControls(CloudSession cloud, Consumer<SearchProposal> apply) {
        super(6);
        this.cloud = cloud;
        this.apply = apply;
        setAlignment(Pos.CENTER_LEFT);
        getStyleClass().add("smart-strip");
        toggle.setAccessibleText("智能搜索");
        toggle.setId("smart-mode");
        toggle.setMinWidth(USE_PREF_SIZE);
        toggle.setTooltip(new Tooltip("智能搜索 · 按回车提交，输入时仅搜索本地"));
        visibleProperty().bind(toggle.selectedProperty());
        managedProperty().bind(visibleProperty());
    }

    SearchProposal plan() { return plan; }

    void filterEdited() {
        if (pending == null && !awaiting) return;
        cancel();
        message = "已调整 · 本地筛选";
        render();
    }

    void cancel() {
        generation++;
        awaiting = false;
        if (pending != null) pending.cancel(true);
        pending = null;
    }

    void edit() {
        cancel();
        plan = null;
        message = cloud.enabled() ? "回车提交到云端 · 输入时仅查本地" : "本地智能搜索 · 可在设置中的「AI 助手」开启智能搜索";
        render();
    }

    void submit(String text) {
        if ((pending != null || awaiting) && submittedText.equals(text)) return;
        cancel();
        submittedText = text;
        if (text.isBlank()) { edit(); apply.accept(null); return; }
        plan = SmartSearch.local(text);
        if (!cloud.enabled() || text.length() > 1000) {
            message = cloud.enabled() ? "超过 1000 字，仅查本地" : "本地匹配 · 云端未开启";
            render();
            apply.accept(plan);
            return;
        }
        message = "正在理解需求 · 先显示本地结果";
        render();
        apply.accept(plan);
        long ticket = generation;
        pending = worker.submit(() -> {
            try {
                var result = cloud.suggest(text);
                Platform.runLater(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    if (result.isEmpty()) {
                        message = "无法解析需求 · 保留本地结果";
                    } else {
                        plan = result.get();
                        awaiting = cloud.reviewEnabled();
                        message = awaiting ? "正在检索候选文件" : "按相关度排序";
                        apply.accept(plan);
                    }
                    render();
                });
            } catch (Exception error) {
                Platform.runLater(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    message = fallback(error);
                    render();
                });
            }
        });
    }

    boolean processing() { return awaiting; }

    void present(String query, List<Result> rows, CandidateReview.Lookup lookup, Runnable check,
                 Consumer<List<Result>> show) {
        show.accept(rows);
        if (!awaiting) return;
        awaiting = false;
        long ticket = generation;
        var submitted = plan;
        pending = worker.submit(() -> {
            try {
                var ranked = CandidateReview.run(cloud.assistant(), query.strip(), submitted, rows, lookup, () -> {
                    if (ticket != generation || Thread.currentThread().isInterrupted()) throw new CancellationException();
                    check.run();
                }, note -> Platform.runLater(() -> {
                    if (generation == ticket) { message = note; render(); }
                }));
                Platform.runLater(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    message = ranked.stream().allMatch(Result::weak) ? "未找到可靠匹配" : "已按相关度精排";
                    render();
                    show.accept(ranked);
                });
            } catch (Exception failure) {
                Platform.runLater(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    message = fallback(failure);
                    render();
                });
            }
        });
    }

    private static String fallback(Exception error) {
        return (error instanceof org.findme.ai.DeepSeekModel.Unavailable ? error.getMessage() : "云端分析未完成")
                + " · 保留本地结果";
    }

    private void render() {
        getChildren().clear();
        var note = new Label(message);
        note.getStyleClass().add("source-muted");
        getChildren().add(note);
        if (plan == null) return;
        if (!plan.exclude().isEmpty()) chip("排除 " + String.join("、", plan.exclude()), 4);
        chip(plan.topic(), 0);
        chip(plan.purpose(), 1);
        chip(plan.fileName().isEmpty() ? "" : "文件名 · " + plan.fileName(), 2);
        chip(plan.content().isEmpty() ? "" : "正文 · " + plan.content(), 3);
    }

    private void chip(String text, int field) {
        if (text.isEmpty()) return;
        var chip = new Button(text + "  ×");
        chip.setMinWidth(0);
        chip.setMaxWidth(144);
        chip.setTooltip(new Tooltip("移除 " + text));
        chip.setOnAction(e -> {
            cancel();
            var old = plan;
            plan = new SearchProposal(field == 2 ? "" : old.fileName(), field == 3 ? "" : old.content(),
                    old.extension(), old.modifiedWithinDays(), field == 0 ? "" : old.topic(),
                    field == 0 ? List.of() : old.related(), field == 1 ? "" : old.purpose(),
                    field == 1 ? List.of() : old.purposeTerms(), field == 4 ? List.of() : old.exclude());
            message = "已调整 · 本地筛选";
            render();
            apply.accept(null);
        });
        getChildren().add(chip);
    }

    @Override public void close() { cancel(); worker.shutdownNow(); }
}
