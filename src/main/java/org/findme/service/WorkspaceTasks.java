package org.findme.service;

import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.ai.CloudAssistant;
import org.findme.model.FileMetadata;
import org.findme.search.SearchFilter;
import org.findme.service.LibrarySearch.Result;
import org.findme.storage.ScanRepository;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;

/** 工作区自动发现只查本地。用户按回车才走既有智能搜索授权、候选复核和降级流程。 */
public final class WorkspaceTasks implements AutoCloseable {
    private final SmartSession session;
    private final Executor dispatch;
    private final Executor worker;
    private final Runnable update;
    private final Map<Long, TaskIntent> tasks = new HashMap<>();
    // 只在会话内记住本次任务的判断，不缓存正文。刷新时重新检索并核对授权、路径及文件属性。
    private record Decision(boolean weak, String reason, int order) {}
    private record Review(SearchProposal plan, Map<FileMetadata, Decision> decisions) {}
    private final Map<Long, Review> reviews = new HashMap<>();
    private Set<Path> members = Set.of();
    private boolean reused;
    private final Set<Path> ignored = new HashSet<>();
    private volatile long generation;
    private ScanRepository repo;
    private Path demo;
    private Set<Long> online;
    private long space;
    private TaskIntent intent = TaskIntent.of("");
    private List<Result> results = List.of();
    private boolean explicit;
    private String status = "";

    public WorkspaceTasks(CloudAssistant cloud, Executor worker, Executor dispatch, Runnable update) {
        this.worker = worker;
        this.update = update;
        this.dispatch = dispatch;
        session = new SmartSession(cloud, dispatch, this::apply);
    }

    public SmartSession session() { return session; }

    public void clear() {
        invalidate();
        forgetReviews();
        tasks.clear();
        ignored.clear();
    }

    public void forgetReviews() { reviews.clear(); }

    public void invalidate() {
        cancel();
        results = List.of();
        intent = TaskIntent.of("");
    }

    public void cancel() {
        generation++;
        session.cancel();
    }

    public void load(ScanRepository repo, Path demo, Set<Long> online, WorkspaceData data, String submitted) {
        long id = data.active() == null ? 0 : data.active().id();
        String name = id == 0 ? "" : data.active().name();
        cancel();
        if (this.repo != repo) clear();
        if (space != id) ignored.clear();
        this.repo = repo;
        this.demo = demo;
        this.online = online;
        members = id == 0 ? Set.of() : data.view().items().stream()
                .map(item -> item.file().path()).collect(java.util.stream.Collectors.toSet());
        space = id;
        explicit = submitted != null;
        if (explicit) {
            ignored.clear();
            reviews.remove(id);
            tasks.put(id, TaskIntent.of(submitted));
        }
        intent = tasks.getOrDefault(id, TaskIntent.of(name));
        results = List.of();
        status = "";
        reused = false;
        if (intent.text().isBlank()) return;
        if (explicit) session.submit(intent.text(), intent.local());
        else apply(reviews.containsKey(id) ? reviews.get(id).plan() : intent.local());
    }

    public String title() { return intent.text(); }
    public void keepFor(long id) {
        if (tasks.containsKey(space)) tasks.put(id, intent);
        if (reviews.containsKey(space)) reviews.put(id, reviews.get(space));
    }
    public String group(Result row, WorkspaceSelection draft) {
        return draft.member(row.file()) ? "已在工作区" : intent.group(row);
    }

    public int newCount(WorkspaceSelection draft, boolean weak) {
        return (int) rows().stream().filter(r -> r.weak() == weak && !draft.member(r.file())).count();
    }

    public List<Result> grouped(WorkspaceSelection draft, boolean weak) {
        var groups = new LinkedHashMap<String, List<Result>>();
        var joined = new ArrayList<Result>();
        for (var row : rows()) {
            if (row.weak() != weak) continue;
            if (draft.member(row.file())) {
                if (!weak) joined.add(row);
            } else groups.computeIfAbsent(intent.group(row), k -> new ArrayList<>()).add(row);
        }
        var ordered = new ArrayList<Result>();
        groups.values().forEach(ordered::addAll);
        ordered.addAll(joined);
        return ordered;
    }

    public List<FileMetadata> forNewSpace(WorkspaceSelection draft, boolean includeMembers) {
        var files = new ArrayList<>(draft.files());
        if (includeMembers) rows().stream().filter(row -> !row.weak()).map(Result::file)
                .filter(draft::member).forEach(files::add);
        return files;
    }

    public boolean submitted() { return explicit; }
    public String source() { return reused ? "沿用 AI 复核 · 本地更新" : "本地推荐 · 回车重新检索"; }
    public String status() { return status; }
    public List<Result> rows() { return results.stream().filter(r -> !ignored.contains(r.file().path())).toList(); }
    public boolean hasIgnored() { return !ignored.isEmpty(); }
    public void restore() { ignored.clear(); }
    public void ignore(Path file) { ignored.add(file); }

    private void apply(SearchProposal plan) {
        var actual = plan != null ? plan : session.plan();
        if (actual == null) return;
        if (plan == null) reviews.remove(space);
        var previous = explicit ? null : reviews.get(space);
        var task = intent;
        var existing = members;
        long ticket = ++generation;
        var source = repo;
        var sample = demo;
        var ids = online;
        var query = title();
        status = "正在查找相关资料…";
        var filter = SearchFilter.recent(actual.extension(), actual.modifiedWithinDays(), 0, Long.MAX_VALUE);
        CandidateReview.Lookup lookup = proposal -> {
            var found = SmartSearch.find(source, sample, ids, "", filter, proposal, () -> ticket != generation);
            var candidates = task.prioritize(found, proposal);
            // 复核名额优先分配给需要补充的资料，已有文件仍可在下方查看。
            return candidates.stream().sorted(Comparator.comparing(Result::weak)
                    .thenComparing(r -> existing.contains(r.file().path()))).toList();
        };
        worker.execute(() -> {
            if (ticket != generation) return;
            try {
                var versions = source.versions();
                var rows = lookup.find(actual);
                Runnable check = () -> {
                    try {
                        if (ticket != generation || !versions.equals(source.versions())) throw new CancellationException();
                    } catch (SQLException e) { throw new CancellationException(); }
                };
                check.run();
                dispatch.execute(() -> {
                    if (ticket != generation) return;
                    session.present(query, rows, lookup, check, ranked -> {
                        if (ticket != generation) return;
                        if (session.reviewed()) {
                            var decisions = new HashMap<FileMetadata, Decision>();
                            for (var row : ranked) decisions.put(row.file(),
                                    new Decision(row.weak(), row.reason(), decisions.size()));
                            reviews.put(space, new Review(actual, decisions));
                        }
                        results = previous == null ? ranked : reuse(ranked, previous);
                        status = ranked.isEmpty() ? "没有找到匹配的资料，试试换个说法或检查文件来源" : "";
                        update.run();
                    }, true);
                });
            } catch (Exception e) {
                dispatch.execute(() -> {
                    if (ticket != generation) return;
                    status = "暂时无法查找，检查文件来源后按回车重试";
                    update.run();
                });
            }
        });
    }

    private List<Result> reuse(List<Result> rows, Review review) {
        var merged = new ArrayList<Result>();
        for (var row : rows) {
            var decision = review.decisions().get(row.file());
            if (decision == null) merged.add(row);
            else {
                reused = true;
                merged.add(new Result(row.file(), row.folder(), row.hits(), decision.reason(), decision.weak()));
            }
        }
        merged.sort(Comparator.comparing(Result::weak).thenComparingInt(row -> {
            var decision = review.decisions().get(row.file());
            return decision == null ? Integer.MAX_VALUE : decision.order();
        }));
        return List.copyOf(merged);
    }

    @Override public void close() { cancel(); session.close(); }
}
