package org.findme.service;

import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.ai.CloudAssistant;
import org.findme.service.LibrarySearch.Result;

import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** 一次查找或推荐的智能搜索状态。调用方通过同一串行执行器接收状态及结果。 */
public final class SmartSession implements AutoCloseable {
    public enum Field { TOPIC, PURPOSE, NAME, CONTENT, EXCLUDE }

    private final CloudAssistant cloud;
    private final Executor dispatch;
    private Runnable changed = () -> {};
    private final Consumer<SearchProposal> apply;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("findme-expand").factory());
    private Future<?> pending;
    private volatile long generation;
    private boolean awaiting;
    private boolean reviewed;
    private SearchProposal plan;
    private String message = "";
    private String submittedText = "";

    SmartSession(CloudAssistant cloud, Executor dispatch, Consumer<SearchProposal> apply) {
        this.cloud = cloud;
        this.dispatch = dispatch;
        this.apply = apply;
    }

    public void onChange(Runnable changed) { this.changed = changed; }
    public String message() { return message; }
    public SearchProposal plan() { return plan; }
    boolean reviewed() { return reviewed; }

    public void filterEdited() {
        if (pending == null && !awaiting) return;
        cancel();
        message = "已调整 · 本地筛选";
        changed.run();
    }

    public void cancel() {
        generation++;
        reviewed = false;
        awaiting = false;
        if (pending != null) pending.cancel(true);
        pending = null;
    }

    public void edit() {
        cancel();
        plan = null;
        message = cloud.enabled() ? "回车提交到云端 · 输入时仅查本地" : "本地智能搜索 · 可在设置中的「AI 助手」开启智能搜索";
        changed.run();
    }

    public void submit(String text) {
        submit(text, SmartSearch.local(text));
    }

    void submit(String text, SearchProposal local) {
        if ((pending != null || awaiting) && submittedText.equals(text)) return;
        cancel();
        submittedText = text;
        if (text.isBlank()) { edit(); apply.accept(null); return; }
        plan = local;
        if (!cloud.enabled() || text.length() > 1000) {
            message = cloud.enabled() ? "超过 1000 字，仅查本地" : "本地匹配 · 云端未开启";
            changed.run();
            apply.accept(plan);
            return;
        }
        message = "正在理解需求 · 先显示本地结果";
        changed.run();
        apply.accept(plan);
        long ticket = generation;
        pending = worker.submit(() -> {
            try {
                var result = cloud.suggestSearch(text);
                dispatch.execute(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    if (result.isEmpty()) {
                        message = "无法解析需求 · 保留本地结果";
                    } else {
                        plan = result.get();
                        awaiting = cloud.reviewEnabled();
                        message = awaiting ? "AI 已解析 · 正在检索候选文件" : "AI 解析需求 · 本地排序";
                        apply.accept(plan);
                    }
                    changed.run();
                });
            } catch (Exception error) {
                dispatch.execute(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    message = fallback(error);
                    changed.run();
                });
            }
        });
    }

    public boolean processing() { return awaiting; }

    void present(String query, List<Result> rows, CandidateReview.Lookup lookup, Runnable check,
                 Consumer<List<Result>> show) {
        present(query, rows, lookup, check, show, false);
    }

    void present(String query, List<Result> rows, CandidateReview.Lookup lookup, Runnable check,
                 Consumer<List<Result>> show, boolean task) {
        show.accept(rows);
        if (!awaiting) return;
        awaiting = false;
        long ticket = generation;
        var submitted = plan;
        pending = worker.submit(() -> {
            try {
                var ranked = CandidateReview.run(cloud, query.strip(), submitted, rows, lookup, () -> {
                    if (ticket != generation || Thread.currentThread().isInterrupted()) throw new CancellationException();
                    check.run();
                }, note -> dispatch.execute(() -> {
                    if (generation == ticket) { message = note; changed.run(); }
                }), task);
                dispatch.execute(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    reviewed = true;
                    message = ranked.stream().allMatch(Result::weak) ? "AI 复核 · 未找到可靠匹配" : "AI 已复核候选";
                    changed.run();
                    show.accept(ranked);
                });
            } catch (Exception failure) {
                dispatch.execute(() -> {
                    if (generation != ticket) return;
                    pending = null;
                    message = fallback(failure);
                    changed.run();
                });
            }
        });
    }

    private static String fallback(Exception error) {
        return (error instanceof org.findme.ai.DeepSeekModel.Unavailable ? error.getMessage() : "云端分析未完成")
                + " · 保留本地结果";
    }

    /** 删除条件只重新执行本地检索。 */
    public void remove(Field field) {
        if (plan == null) return;
        cancel();
        var old = plan;
        plan = new SearchProposal(field == Field.NAME ? "" : old.fileName(),
                field == Field.CONTENT ? "" : old.content(), old.extension(), old.modifiedWithinDays(),
                field == Field.TOPIC ? "" : old.topic(), field == Field.TOPIC ? List.of() : old.related(),
                field == Field.PURPOSE ? "" : old.purpose(), field == Field.PURPOSE ? List.of() : old.purposeTerms(),
                field == Field.EXCLUDE ? List.of() : old.exclude());
        message = "已调整 · 本地筛选";
        changed.run();
        apply.accept(null);
    }

    @Override public void close() { cancel(); worker.shutdownNow(); }
}
