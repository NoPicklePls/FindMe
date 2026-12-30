package org.findme.service;

import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.ai.CloudAssistant;
import org.findme.search.SearchFilter;
import org.findme.service.LibrarySearch.Result;
import org.findme.service.LibrarySearch.Scope;
import org.findme.storage.ScanRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 文件查找的任务调度。worker 由调用方管理，dispatch 串行接收结果与取消操作。 */
public final class SearchController implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SearchController.class);
    private final SourceController sources;
    private final ExecutorService worker;
    private final Executor dispatch;
    private final SmartSession smart;
    private volatile DemoLibrary examples;
    private volatile long revision;

    public SearchController(SourceController sources, ExecutorService worker, Executor dispatch,
                            CloudAssistant cloud, Consumer<SearchProposal> apply) {
        this.sources = sources;
        this.worker = worker;
        this.dispatch = dispatch;
        smart = new SmartSession(cloud, dispatch, apply);
    }

    public SmartSession smart() { return smart; }

    public void invalidate() { revision++; }

    public Path demoRoot() { return examples == null ? null : examples.root(); }

    public ScanRepository repository(boolean sample) {
        if (sample) return examples == null ? null : examples.repository();
        return sources.library() == null || !sources.problem().isEmpty() ? null : sources.library().repository();
    }

    public void search(boolean sample, String text, Scope mode, SearchFilter filter, String location,
                       Set<Long> online, BiConsumer<List<Result>, String> show, Consumer<String> message) {
        long request = ++revision;
        var plan = smart.plan();
        if (plan == null && mode != Scope.NAME && text.codePointCount(0, text.length()) > 256) {
            message.accept("正文查询最多输入 256 个字符");
            return;
        }
        worker.execute(() -> {
            if (request != revision) return;
            try {
                if (sample && examples == null) examples = DemoLibrary.open();
                List<Result> rows;
                var source = plan == null ? null : sample ? examples.repository() : sources.library().repository();
                var versions = source == null ? null : source.versions();
                if (plan != null) {
                    rows = SmartSearch.find(source, sample ? examples.root() : null, online, location, filter,
                            plan, () -> request != revision);
                } else {
                    rows = sample ? examples.search(text, mode, filter, location)
                            : LibrarySearch.personal(sources.library(), text, mode, filter, location, () -> request != revision);
                }
                dispatch.execute(() -> {
                    // 快速连续输入时，不让较早提交的结果覆盖当前查询。
                    if (revision != request) return;
                    if (!sample && rows.isEmpty()) {
                        if (sources.busyCount() > 0) {
                            show.accept(rows, "正在更新文件库…");
                            return;
                        }
                        if (sources.sources().stream().noneMatch(s -> s.online() && !s.paused())) {
                            show.accept(rows, "来源已暂停或离线，请检查文件来源");
                            return;
                        }
                    }
                    if (plan != null) {
                        smart.present(text, rows, expanded -> worker.submit(() ->
                                SmartSearch.find(source, sample ? examples.root() : null, online, location, filter,
                                        expanded, () -> revision != request)).get(), () -> {
                            try {
                                if (revision != request || !versions.equals(source.versions()))
                                    throw new CancellationException();
                            } catch (SQLException e) { throw new CancellationException(); }
                        }, candidates -> {
                            if (revision != request) return;
                            show.accept(candidates, "");
                        });
                        return;
                    }
                    show.accept(rows, "");
                });
            } catch (CancellationException ignored) {
                // 用户已修改搜索条件，后续任务会更新界面。
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                LOG.error("桌面离线查询失败", e);
                dispatch.execute(() -> {
                    if (revision == request) message.accept("查询失败，按回车重试");
                });
            }
        });
    }

    @Override public void close() {
        invalidate();
        smart.close();
        worker.execute(() -> {
            try {
                if (examples != null) examples.close();
            } catch (IOException e) {
                LOG.warn("桌面样例清理未完成", e);
            }
        });
    }
}
