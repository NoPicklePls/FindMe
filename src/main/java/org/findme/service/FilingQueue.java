package org.findme.service;

import org.findme.ai.FilingModel.*;
import org.findme.ai.FilingModel;
import org.findme.model.FileMetadata;
import org.findme.search.ContentReader;
import org.findme.storage.*;
import org.findme.storage.FilingStore.*;
import org.findme.storage.WorkspaceCatalog.*;

import java.io.IOException;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** 云端请求单独串行执行。每个任务绑定提交时的库、工作区及授权会话。 */
public final class FilingQueue implements AutoCloseable {
    public enum Mode { NEW, PENDING, ALL, RETRY, OUTLINE }
    public record Key(ScanRepository repo, long space) {}
    public record Draft(Settings settings, List<String> paths) {}
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().daemon().name("findme-filing").factory());
    private final Map<Key,Set<FutureTask<Void>>> jobs = new HashMap<>();
    private final Map<Key,String> messages = new HashMap<>();
    private final Map<Key,Draft> drafts = new HashMap<>();
    private volatile FilingModel session;
    private Consumer<Key> listener = key -> {};
    private final Executor dispatch;

    public FilingQueue(Executor dispatch) { this.dispatch = dispatch; }
    public void observe(Consumer<Key> listener) { this.listener = listener; }

    public synchronized void configure(FilingModel model) {
        session = model;
        for (var key : List.copyOf(jobs.keySet())) cancel(key);
        drafts.clear();
        messages.clear();
    }
    public boolean enabled() { return session != null; }
    public synchronized boolean busy(Key key) { return jobs.containsKey(key); }
    public synchronized String status(Key key) { return messages.getOrDefault(key,""); }
    public synchronized Draft draft(Key key) { return drafts.get(key); }
    public synchronized void discard(Key key) { drafts.remove(key); messages.remove(key); }
    public synchronized void cancel(Key key) {
        var list = jobs.remove(key);
        if (list != null) {
            list.forEach(f -> f.cancel(true));
            worker.purge();
            publishStatus(key,"已取消，已完成的归类保留");
        }
    }
    private void publishStatus(Key key, String message) {
        messages.put(key,message);
        dispatch.execute(() -> listener.accept(key));
    }

    public void attach(WorkspaceStore store, ScanRepository repo) {
        store.onAdded((id,file) -> enqueue(new Key(repo,id), Mode.NEW, file));
    }

    public void configure(Key key, Settings settings, Mode mode) throws SQLException {
        new FilingStore(key.repo()).configure(key.space(), settings);
        if (mode != null && !enqueue(key, mode, null)) throw new IllegalArgumentException("暂时无法加入队列，请稍后重试");
    }

    public void applyOutline(Key key, String text, boolean start) throws SQLException {
        new FilingStore(key.repo()).applyOutline(key.space(), text);
        discard(key);
        if (start) enqueue(key, Mode.PENDING, null);
    }

    synchronized boolean enqueue(Key key, Mode mode, FileMetadata file) {
        var model = session;
        if (model == null || mode != Mode.NEW && busy(key)) return false;
        // 网络实现可能吞掉线程中断，另存取消标记，禁止迟到的结果写回。
        var cancelled = new AtomicBoolean();
        var task = new FutureTask<Void>(() -> {
            String result = "整理中断，可重新整理";
            try {
                result = execute(key,model,mode,file,cancelled);
            } catch (CancellationException | InterruptedException e) {
                result = "任务已取消或文件库已更新";
            } catch (org.findme.ai.DeepSeekModel.Unavailable e) {
                result = e.getMessage();
            } catch (Exception e) {
                result = "整理失败，请检查授权、网络及模型设置后重试";
            }
            synchronized (FilingQueue.this) {
                if (!cancelled.get() && model == session) messages.put(key,result);
            }
            return null;
        }) {
            @Override public boolean cancel(boolean interrupt) {
                cancelled.set(true);
                return super.cancel(interrupt);
            }
            @Override protected void done() {
                synchronized (FilingQueue.this) {
                    var set = jobs.get(key);
                    if (set == null || !set.remove(this)) return;
                    if (set.isEmpty()) jobs.remove(key);
                    publishStatus(key,set.isEmpty() ? status(key) : "整理中 · 还有 " + set.size() + " 个任务");
                }
            }
        };
        try {
            worker.execute(task);
            jobs.computeIfAbsent(key,k -> new HashSet<>()).add(task);
            publishStatus(key,"等待整理 · " + jobs.get(key).size() + " 个任务");
            return true;
        } catch (RejectedExecutionException e) {
            publishStatus(key,"队列已满，未处理的文件可稍后批量整理");
            return false;
        }
    }

    private void check(FilingModel model, AtomicBoolean cancelled) {
        if (cancelled.get() || session != model || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private String execute(Key key, FilingModel model, Mode mode, FileMetadata file, AtomicBoolean cancelled) throws Exception {
        check(model,cancelled);
        var store = new FilingStore(key.repo());
        var prefs = store.settings(key.space());
        if (mode == Mode.NEW && !prefs.automatic()) return "自动整理已关闭";
        var view = store.view(key.space(),file);
        if (mode == Mode.OUTLINE) {
            var names = view.items().stream().limit(60)
                    .map(i -> CandidateReview.maskName(i.file().fileName())).toList();
            if (names.isEmpty() && prefs.instructions().isBlank()) return "请先添加文件或填写整理要求";
            check(model,cancelled);
            var paths = model.outline(prefs.instructions(),view.categories(),names);
            synchronized (this) {
                check(model,cancelled);
                drafts.put(key,new Draft(prefs,paths));
            }
            return "分类方案已生成，点击查看并确认";
        }
        if (view.categories().isEmpty()) return "请先生成分类方案或手动新建分类";
        var previous = new HashMap<String,String>();
        if (mode != Mode.NEW) for (var entry : store.history(key.space(),view))
            if (entry.current()) previous.putIfAbsent(entry.revision(),entry.state());
        var items = view.items().stream().filter(i -> i.origin() != Origin.MANUAL)
                .filter(i -> mode == Mode.ALL || (mode == Mode.RETRY ? "失败".equals(previous.get(i.revision()))
                        : i.origin() == Origin.PENDING && !"待确认".equals(previous.get(i.revision())))).toList();
        if (items.isEmpty()) return "没有需要处理的文件";
        int done = 0, applied = 0, review = 0, errors = 0, skipped = 0;
        for (var item : items) {
            check(model,cancelled);
            synchronized (this) {
                check(model,cancelled);
                done++;
                int waiting = jobs.get(key).size() - 1;
                publishStatus(key, mode == Mode.NEW ? "正在归类新文件 · 排队 " + waiting + " 份"
                        : "整理中 · " + done + " / " + items.size());
            }
            try {
                var ticket = store.prepare(item,view.categories(),prefs);
                Decision answer;
                try {
                    answer = classify(model,store,ticket,cancelled);
                } catch (org.findme.ai.DeepSeekModel.Unavailable e) {
                    store.record(ticket,new Decision(0,"error",e.getMessage(),List.of()),
                            () -> !cancelled.get() && session == model && !Thread.currentThread().isInterrupted());
                    return e.getMessage() + " · 已停止本批整理，保留已完成项";
                } catch (IOException e) {
                    answer = new Decision(0,"error","请求失败，可重试",List.of());
                }
                store.record(ticket,answer,() -> !cancelled.get() && session == model && !Thread.currentThread().isInterrupted());
                switch (answer.level()) {
                    case "high" -> applied++;
                    case "review" -> review++;
                    case "error" -> errors++;
                }
            } catch (IllegalArgumentException stale) {
                skipped++;
            }
        }
        return "上次整理    已归类 " + applied + " · 待确认 " + review + " · 未匹配 " + (done-applied-review-errors-skipped)
                + (errors == 0 ? "" : " · 失败 " + errors) + (skipped == 0 ? "" : " · 跳过 " + skipped);
    }

    private Decision classify(FilingModel model, FilingStore store, Ticket ticket, AtomicBoolean cancelled) throws Exception {
        var file = ticket.item().file();
        var prefs = ticket.settings();
        String name = CandidateReview.maskName(file.fileName());
        String time = file.lastModifiedTime().toString();
        var simple = new Evidence(name,file.extension(),file.sizeBytes(),time,"","");
        check(model,cancelled);
        var result = model.decide(prefs.instructions(),ticket.choices(),simple,prefs.tags());
        if (result.level().equals("high") || !model.content()) return result;
        check(model,cancelled);
        store.check(ticket);
        String folder = ticket.scope().root().equals(file.path().getParent()) ? ""
                : CandidateReview.maskName(file.path().getParent().getFileName().toString());
        String excerpt = "";
        try {
            String text = CandidateReview.mask(ContentReader.sample(ticket.scope(),file));
            excerpt = text.substring(0,Math.min(400,text.length()));
        } catch (IOException unavailable) {
            // 无法解析时保留第一轮的建议，仍可使用已授权目录线索。
        }
        if (folder.isBlank() && excerpt.isBlank()) return result;
        store.check(ticket);
        check(model,cancelled);
        var evidence = new Evidence(name,file.extension(),file.sizeBytes(),time,folder,excerpt);
        return model.decide(prefs.instructions(),ticket.choices(),evidence,prefs.tags());
    }

    @Override public void close() { configure(null); worker.shutdownNow(); }
}
