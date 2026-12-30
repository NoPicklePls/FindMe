package org.findme.desktop;

import javafx.animation.FadeTransition;
import javafx.concurrent.Task;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.findme.desktop.OrganizedFiles.Row;
import org.findme.model.FileMetadata;
import org.findme.search.DuplicateFinder;
import org.findme.search.VersionFinder;
import org.findme.search.VersionSimilarity;
import org.findme.service.FilingQueue;
import org.findme.service.LibrarySearch;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceStore;
import org.findme.workspace.FileClassifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** 打开时固定搜索范围。只有按下开始按钮才会读取文件内容。 */
final class OrganizePanel extends StackPane {
    enum Tab { DUPLICATES, VERSIONS, WORKSPACE }

    private static final Logger LOG = LoggerFactory.getLogger(OrganizePanel.class);
    private final Executor worker;
    private final ResultActions actions;
    private final Runnable focusSearch;
    private final Label library = new Label();
    private final Label status = new Label();
    private final VBox controls = new VBox(10);
    private final OrganizedFiles files;
    private final EnumMap<Tab, Button> tabs = new EnumMap<>(Tab.class);
    private final EnumMap<Tab, Comparison> reports = new EnumMap<>(Tab.class);
    private final Button close = Icon.button("关闭文件整理", "M6 6l12 12M6 18 18 6");
    private final HBox switcher = new HBox(3);
    private ScanRepository repository;
    private WorkspaceControls workspace;
    private List<LibrarySearch.Result> rows;
    private FileMetadata reference;
    private Tab tab;
    private Task<?> pending;
    private boolean saving;
    private final FileClassifier classifier;
    FilingQueue filing;
    private java.util.function.LongConsumer manage;

    void onManage(java.util.function.LongConsumer manage) { this.manage = manage; }

    void manage(long id) {
        close();
        manage.accept(id);
    }

    boolean canManage() { return manage != null; }

    OrganizePanel(Executor worker, ResultActions actions, Runnable focusSearch) {
        this(worker, actions, focusSearch, null);
    }

    OrganizePanel(Executor worker, ResultActions actions, Runnable focusSearch, FileClassifier classifier) {
        this.classifier = classifier;
        this.worker = worker;
        this.actions = actions;
        this.focusSearch = focusSearch;
        files = new OrganizedFiles(actions);
        getStylesheets().add(getClass().getResource("organize.css").toExternalForm());
        getStyleClass().add("source-overlay");
        setId("organizer");
        setVisible(false);
        managedProperty().bind(visibleProperty());
        setPadding(new Insets(22));
        close.getStyleClass().add("source-close");
        close.setOnAction(e -> dismiss());
        tabs.put(Tab.DUPLICATES, new Button("精确查重"));
        tabs.put(Tab.VERSIONS, new Button("相似版本"));
        tabs.put(Tab.WORKSPACE, new Button("工作区"));
        switcher.getStyleClass().add("organize-tabs");
        tabs.forEach((key, button) -> {
            button.setOnAction(e -> {
                if (tab != key) select(key, reference);
            });
            switcher.getChildren().add(button);
        });
        library.getStyleClass().add("source-muted");
        library.setMaxWidth(Double.MAX_VALUE);
        library.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(library, Priority.ALWAYS);
        var header = line(12, switcher, library, close);
        status.getStyleClass().add("source-muted");
        status.setWrapText(true);
        status.managedProperty().bind(status.visibleProperty());
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        VBox.setVgrow(files, Priority.ALWAYS);
        var panel = new VBox(14, header, controls, status, files);
        panel.getStyleClass().addAll("source-panel", "organize-panel");
        panel.setMaxSize(700, 532);
        panel.setMinHeight(0);
        getChildren().add(panel);
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                if (!saving) dismiss();
                e.consume();
            }
        });
        setOnMouseClicked(e -> {
            if (e.getTarget() == this && !saving) dismiss();
        });
    }

    void open(ScanRepository repository, Path sampleRoot, List<LibrarySearch.Result> rows,
              LibrarySearch.Result selected, Tab requested) {
        this.repository = repository;
        this.rows = rows;
        reference = selected == null ? null : selected.file();
        var store = new WorkspaceStore(repository, classifier);
        if (filing != null) filing.attach(store, repository);
        workspace = new WorkspaceControls(this, store);
        files.setSampleRoot(sampleRoot);
        library.setText(sampleRoot != null ? "样例库 · 退出后清空" : "我的文件库");
        actions.hideMenu();
        setVisible(true);
        select(requested, reference);
        close.requestFocus();
        var fade = new FadeTransition(Duration.millis(150), this);
        fade.setFromValue(0);
        fade.setToValue(1);
        fade.play();
    }

    private void select(Tab requested, FileMetadata target) {
        stopTask();
        tab = requested;
        tabs.forEach((key, button) -> button.pseudoClassStateChanged(PseudoClass.getPseudoClass("active"), key == tab));
        message("", false);
        controls.getChildren().clear();
        files.show(List.of(), "", "", null);
        if (tab == Tab.WORKSPACE) {
            controls.getChildren().add(workspace);
            workspace.open(target);
            return;
        }

        boolean exact = tab == Tab.DUPLICATES;
        String title = exact ? "当前结果中的 " + rows.size() + " 份文件"
                : reference == null ? "请先在查找页选一份文档" : "与「" + reference.fileName() + "」比较";
        var heading = new Label(title);
        heading.getStyleClass().add("panel-title");
        heading.setMinWidth(0);
        if (!exact && reference != null) heading.setTooltip(new Tooltip(reference.path().toString()));
        var rule = new Label(exact ? "仅检查有正文权限的普通文件，包含非文档。逐字节核对，保留所有原件。"
                : "只比较有正文权限的 TXT、PDF、DOCX。相似度达到 " + VersionSimilarity.THRESHOLD
                + "% 时提示，请自行核对。");
        rule.setWrapText(true);
        rule.getStyleClass().add("source-muted");
        var intro = new VBox(6, heading, rule);
        intro.setMinWidth(0);
        HBox.setHgrow(intro, Priority.ALWAYS);
        var start = new Button(exact ? "开始查重" : "开始比较");
        start.setMinWidth(USE_PREF_SIZE);
        start.getStyleClass().add("source-primary");
        start.setDisable(rows.size() < 2 || (!exact && reference == null));
        start.setOnAction(e -> {
            if (pending != null) {
                select(tab, reference);
                message("已取消比较", false);
            } else {
                reports.remove(requested);
                start.setText("取消");
                files.show(List.of(), "正在核对文件，请稍候…", "", null);
                status.setText("");
                var input = rows;
                var base = reference;
                var current = repository;
                run(() -> compare(current, input, exact ? null : base), false, report -> {
                    reports.put(requested, report);
                    select(requested, base);
                }, () -> {
                    start.setText(exact ? "开始查重" : "开始比较");
                    files.show(List.of(), "请检查文件状态、搜索范围和正文授权后重试", "", null);
                });
            }
        });
        controls.getChildren().add(line(14, intro, start));
        var report = reports.get(tab);
        if (report == null) {
            String hint = rows.size() < 2 ? "请返回查找页，扩大搜索范围至至少两份文件"
                    : exact ? "相同内容的文件会按组显示在这里" : "将排除完全相同的副本，按正文相似度排序";
            files.show(List.of(), hint, "", null);
        } else {
            start.setText("重新检查");
            message(report.summary(), false);
            files.show(report.entries(), report.empty(), "加入工作区…", file -> select(Tab.WORKSPACE, file));
        }
    }

    private record Comparison(String summary, String empty, List<Row> entries) {}

    private Comparison compare(ScanRepository current, List<LibrarySearch.Result> input, FileMetadata base)
            throws Exception {
        var candidates = input.stream().map(LibrarySearch.Result::file).toList();
        var entries = new ArrayList<Row>();
        List<DuplicateFinder.Failure> failures;
        String summary, empty;
        if (base == null) {
            var report = new DuplicateFinder(current, Thread.currentThread()::isInterrupted).find(candidates);
            int group = 0;
            for (var copies : report.groups()) {
                String label = "第 " + ++group + " 组";
                for (var file : copies) entries.add(new Row(file, label));
            }
            summary = "可查 " + report.eligible() + " 份   ·   重复 " + group + " 组，共 " + entries.size() + " 份";
            empty = report.eligible() < 2 ? "可查文件不足两份，请检查正文授权或扩大范围" : "未发现内容完全相同的文件";
            failures = report.failures();
        } else {
            var report = new VersionFinder(current, Thread.currentThread()::isInterrupted).find(base, candidates);
            for (var match : report.matches()) entries.add(new Row(match.file(), match.score() + "%"));
            summary = "已比较 " + report.compared() + " 份   ·   相似 " + entries.size() + " 份   ·   排除副本 "
                    + report.copies() + " 份";
            empty = "未找到其他相似版本，过短或重复过多的正文不参与推荐";
            failures = report.failures();
        }
        if (!failures.isEmpty()) summary += "   ·   未完成 " + failures.size() + " 份，见列表末尾";
        for (var failure : failures) entries.add(new Row(failure.file(), "未完成", failure.message()));
        return new Comparison(summary, empty, List.copyOf(entries));
    }

    void members(List<Row> rows, String empty, Consumer<FileMetadata> remove) {
        files.show(rows, empty, "移出工作区", remove);
    }

    void message(String value, boolean error) {
        status.setText(value);
        status.pseudoClassStateChanged(PseudoClass.getPseudoClass("error"), error);
    }

    <T> void run(Callable<T> operation, boolean write, Consumer<T> done, Runnable failed) {
        stopTask();
        saving = write;
        close.setDisable(write);
        switcher.setDisable(write);
        if (tab == Tab.WORKSPACE) {
            controls.setDisable(true);
            files.setDisable(true);
        }
        var task = new Task<T>() {
            @Override
            protected T call() throws Exception {
                return operation.call();
            }
        };
        pending = task;
        task.setOnSucceeded(e -> {
            if (task != pending) return;
            finish();
            done.accept(task.getValue());
        });
        task.setOnFailed(e -> {
            if (task != pending) return;
            finish();
            failed.run();
            var error = task.getException();
            if (error instanceof IOException || error instanceof IllegalArgumentException
                    || error instanceof CancellationException) {
                message(error.getMessage() == null ? "文件无法读取，请刷新后重试" : error.getMessage(), true);
            } else {
                LOG.warn("文件整理失败", error);
                message("操作未完成，请检查文件库或查看日志", true);
            }
        });
        worker.execute(task);
    }

    private void finish() {
        pending = null;
        saving = false;
        close.setDisable(false);
        switcher.setDisable(false);
        controls.setDisable(false);
        files.setDisable(false);
    }

    private void stopTask() {
        if (pending != null && !saving) pending.cancel(true);
        finish();
    }

    /** 后台核对可能未改变任何文件。保留编辑中的工作区名称和进行中的写入。 */
    void updated(List<LibrarySearch.Result> current) {
        if (!isVisible()) return;
        boolean changed = !rows.equals(current);
        if (changed) {
            rows = current;
            reports.clear();
            if (reference != null && rows.stream().noneMatch(row -> row.file().equals(reference))) {
                reference = null;
            }
        }
        if (tab == Tab.WORKSPACE) {
            workspace.refresh(current, saving);
        } else if (changed) {
            select(tab, reference);
            message("文件库已更新，已清除旧的比较结果", false);
        }
    }

    private void dismiss() {
        close();
        focusSearch.run();
    }

    void close() {
        stopTask();
        setVisible(false);
        reports.clear();
        controls.getChildren().clear();
        files.show(List.of(), "", "", null);
        files.setSampleRoot(null);
        repository = null;
        workspace = null;
        reference = null;
        rows = List.of();
    }

    static HBox line(double gap, Node... items) {
        var line = new HBox(gap, items);
        line.setAlignment(Pos.CENTER_LEFT);
        return line;
    }
}
