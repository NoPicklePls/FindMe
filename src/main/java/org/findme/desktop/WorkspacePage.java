package org.findme.desktop;

import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.util.Duration;
import javafx.util.StringConverter;
import org.findme.model.FileMetadata;
import org.findme.service.CloudSession;
import org.findme.service.WorkspaceData;
import org.findme.service.WorkspaceSelection;
import org.findme.service.WorkspaceTasks;
import org.findme.storage.ExportReview;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.Tag;
import org.findme.storage.WorkspaceCatalog;
import org.findme.storage.WorkspaceStore.Workspace;
import org.findme.storage.WorkspaceStore;
import org.findme.workspace.FileClassifier.Category;
import org.findme.workspace.FileClassifier;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.findme.desktop.OrganizePanel.line;

/** 3.4 独立文件管理页。复用查找页的当前库、后台队列和打开文件前的安全检查。 */
final class WorkspacePage extends StackPane implements AutoCloseable {
    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");
    private final Executor worker;
    private final Supplier<ScanRepository> current;
    private final Runnable home;
    private final VBox surface = new VBox();
    private final VBox side = new VBox(3);
    private final VBox main = new VBox(14);
    private final TextField query = new TextField();
    private final ComboBox<Workspace> picker = new ComboBox<>();
    private final Label library = new Label();
    private final Button more = new Button("•••");
    private final WorkspaceDialogs dialogs = new WorkspaceDialogs(this);
    private final WorkspaceFiles files = new WorkspaceFiles(this, dialogs::edit);
    private long selected, category = -1;
    private Tag tag;
    private boolean board, loading, changed, writing;
    private int request;
    private ContextMenu menu;
    final ResultActions actions;
    WorkspaceData data;
    ScanRepository repository;
    WorkspaceStore store;
    WorkspaceCatalog catalog;
    private final Supplier<Set<Long>> sources;
    private final FileClassifier classifier;
    private final FilingControls filing;

    enum Mode { OVERVIEW, FILES, STARS, TASK, PICK, ACTIVITY }
    private Mode mode = Mode.OVERVIEW;
    private final WorkspaceTasks tasks;
    private final WorkspaceOverview overview;
    private final WorkspacePicker additions;
    private final Map<Long, WorkspaceSelection> drafts = new HashMap<>();
    private Path demoRoot;
    private String incoming;
    private WorkspaceStore.Batch batch;
    private final Button send = Icon.button("查找任务资料", Icon.UP);

    WorkspaceSelection selection() {
        return drafts.computeIfAbsent(selected, k -> new WorkspaceSelection());
    }

    void go(Mode next) {
        if (next == Mode.TASK) additions.newTask();
        if (next == Mode.PICK && mode == Mode.PICK) { focusInput(); return; }
        if (next != Mode.PICK && mode == Mode.PICK) additions.cancel();
        if (next == Mode.PICK && mode != Mode.PICK) additions.open();
        mode = next;
        category = -1;
        tag = null;
        board = false;
        loading = true;
        query.setText(next == Mode.TASK ? tasks.title() : "");
        loading = false;
        render();
        var fade = new FadeTransition(Duration.millis(150), main);
        fade.setFromValue(.6);
        fade.setToValue(1);
        fade.play();
    }

    void submitTask(String text) {
        if (text.isBlank()) return;
        additions.newTask();
        incoming = text.strip();
        if (data == null) return;
        discover();
        go(Mode.TASK);
    }

    private void discover() {
        tasks.load(repository, demoRoot, sources.get(), data, incoming);
        incoming = null;
    }

    private void recommendationsReady() {
        if (data == null || !isVisible()) return;
        if (mode == Mode.OVERVIEW || mode == Mode.TASK) render();
    }

    private void shortcut(String name, String icon, Mode next) {
        var link = button(name, "ws-link", () -> go(next));
        if (next == Mode.PICK) link.setId("ws-add-link");
        link.setGraphic(Icon.line(icon, 15));
        link.setMaxWidth(Double.MAX_VALUE);
        link.setMinWidth(0);
        HBox.setHgrow(link, Priority.ALWAYS);
        var row = line(1, link);
        row.getStyleClass().add("ws-nav");
        row.pseudoClassStateChanged(ACTIVE, mode == next);
        side.getChildren().add(row);
    }

    void pick() { go(Mode.PICK); }

    boolean picking() { return mode == Mode.PICK && isVisible() && data != null; }
    void selectionChanged() {
        if (data == null) return;
        var link = (Button) side.lookup("#ws-add-link");
        if (mode != Mode.PICK || link == null) { render(); return; }
        link.setText(addTitle());
        renderFiles();
    }

    private String addTitle() {
        return "添加文件" + (selection().size() == 0 ? "" : "  ·  " + selection().size());
    }

    void addSelected() {
        if (data.active() == null) { createFromSelection(false); return; }
        join(null, selection().files());
    }

    void createFromSelection(boolean includeMembers) {
        var list = tasks.forNewSpace(selection(), includeMembers);
        if (list.isEmpty()) { actions.feedback("请先选择文件", true); return; }
        var field = new TextField();
        field.setId("ws-name");
        field.setPromptText("例如，Java 课设答辩");
        var body = new VBox(10, field, new Label("将 " + list.size() + " 份资料关联到新工作区，保留原件和已有工作区。"));
        Runnable create = () -> join(field.getText(), list);
        field.setOnAction(e -> create.run());
        dialogs.present("另存为新工作区", body, "创建并加入", create, false, "取消", this::cancelDialog);
        field.requestFocus();
    }

    private void join(String name, List<FileMetadata> list) {
        if (list.isEmpty()) return;
        long id = selected;
        var service = store;
        var draft = selection();
        runBusy(() -> service.addBatch(id, name, list), result -> {
            dialogs.hide();
            draft.clear();
            if (name != null) tasks.keepFor(result.space());
            selectSpace(result.space());
            batch = result;
        });
    }

    private Node receipt() {
        var result = batch;
        var message = new Label("已加入 " + result.added() + " 份"
                + (result.duplicates() > 0 ? "  ·  跳过重复 " + result.duplicates() + " 份" : "")
                + (result.stale() > 0 ? "  ·  已失效 " + result.stale() + " 份" : ""));
        HBox.setHgrow(message, Priority.ALWAYS);
        message.setMaxWidth(Double.MAX_VALUE);
        var bar = line(8, message);
        var service = store;
        if (result.added() > 0) bar.getChildren().add(button("撤销", "source-link", () ->
                runBusy(() -> service.undo(result), count -> {
                    batch = null;
                    refresh(false);
                    actions.feedback("已撤销 " + count + " 份关联，原件保留", false);
                })));
        bar.getChildren().add(button("关闭", "source-link", () -> { batch = null; render(); }));
        bar.getStyleClass().add("ws-notes");
        return bar;
    }

    void star(Item item) {
        var service = store;
        save(() -> service.star(item), item.starred() ? "已取消重点" : "已标为重点");
    }

    void opened(Item item) {
        var service = store;
        worker.execute(() -> {
            try {
                service.opened(item.workspaceId(), item.file());
                Platform.runLater(() -> { if (store == service) refresh(false); });
            } catch (SQLException | IllegalArgumentException failure) {
                LoggerFactory.getLogger(WorkspacePage.class).debug("打开记录未更新", failure);
            }
        });
    }

    void preview(FileMetadata file, String reason) {
        dialogs.preview(file, reason);
    }

    void edit(Item item) { dialogs.edit(item); }
    void icon(String extension, Consumer<Image> target) {
        files.icon(extension, target);
    }

    WorkspacePage(WindowFrame frame, Executor worker, Supplier<ScanRepository> current,
                  ResultActions actions, Runnable home, Runnable search, Supplier<Set<Long>> sources,
                  FileClassifier classifier, CloudSession cloud) {
        this.worker = worker;
        this.current = current;
        this.actions = actions;
        this.home = home;
        this.sources = sources;
        this.classifier = classifier;
        filing = new FilingControls(this, dialogs, cloud.filing());
        tasks = new WorkspaceTasks(cloud.assistant(), worker, Platform::runLater, this::recommendationsReady);
        overview = new WorkspaceOverview(this, tasks, this::reviewExports);
        additions = new WorkspacePicker(this, tasks, worker);
        setVisible(false);
        managedProperty().bind(visibleProperty());
        setId("workspace-page");
        getStyleClass().add("workspace-page");
        getStylesheets().add(getClass().getResource("workspace.css").toExternalForm());
        var brand = Icon.button("工作区返回首页", "M15 5l-7 7 7 7");
        brand.setText("FindMe");
        brand.getStyleClass().add("brand");
        brand.setOnAction(e -> home.run());
        picker.setId("ws-picker");
        picker.setAccessibleText("切换工作区");
        picker.setPromptText("工作区");
        picker.setConverter(new StringConverter<>() {
            @Override public String toString(Workspace w) { return w == null ? "" : w.name(); }
            @Override public Workspace fromString(String value) { throw new UnsupportedOperationException(); }
        });
        picker.setOnAction(e -> {
            if (!loading && picker.getValue() != null && picker.getValue().id() != selected) {
                selectSpace(picker.getValue().id());
            }
        });
        more.setAccessibleText("管理工作区");
        more.setTooltip(new Tooltip("新建、重命名或删除工作区"));
        more.getStyleClass().add("source-more");
        more.setOnAction(e -> spaceMenu());
        query.setPromptText("搜索工作区文件");
        query.setAccessibleText("搜索工作区文件");
        query.setId("ws-query");
        query.setMinWidth(0);
        query.textProperty().addListener((o, old, value) -> {
            if (loading || data == null) return;
            if (mode == Mode.PICK) additions.filter(value);
            else if (mode == Mode.FILES || mode == Mode.STARS) renderFiles();
            else if (mode == Mode.TASK && !value.equals(tasks.title())) tasks.cancel();
        });
        send.getStyleClass().add("ws-send");
        send.managedProperty().bind(send.visibleProperty());
        send.setOnAction(e -> submitTask(query.getText()));
        query.setOnAction(e -> { if (send.isVisible()) submitTask(query.getText()); });
        HBox.setHgrow(query, Priority.ALWAYS);
        var searchBox = line(8, Icon.line(Icon.SEARCH, 17), query, send);
        searchBox.getStyleClass().add("ws-search");
        searchBox.setMinWidth(0);
        HBox.setHgrow(searchBox, Priority.ALWAYS);
        var bar = line(8, picker, more, searchBox);
        bar.maxWidthProperty().bind(Bindings.min(650, widthProperty().subtract(334)));
        var header = frame.header(brand, bar);
        header.setMinHeight(USE_PREF_SIZE);
        var scroll = new ScrollPane(side);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(0);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        library.getStyleClass().add("source-muted");
        var lookup = button("文件查找", "source-link", search);
        var rail = new VBox(8, scroll, line(4, library, lookup));
        rail.getStyleClass().add("ws-rail");
        rail.prefWidthProperty().bind(Bindings.min(224, widthProperty().multiply(.228)));
        rail.setMinWidth(USE_PREF_SIZE);
        rail.setMaxWidth(USE_PREF_SIZE);
        main.setMinSize(0, 0);
        main.getStyleClass().add("ws-main");
        HBox.setHgrow(main, Priority.ALWAYS);
        var body = new HBox(22, rail, main);
        body.getStyleClass().add("ws-body");
        body.setMinHeight(0);
        VBox.setVgrow(body, Priority.ALWAYS);
        surface.getChildren().addAll(header, body);
        getChildren().addAll(surface, dialogs);
        surface.disableProperty().bind(dialogs.visibleProperty());
        setOnKeyPressed(e -> {
            if (actions.confirming()) return;
            if (e.getCode() == KeyCode.A && e.isShortcutDown() && !dialogs.isVisible()
                    && !(e.getTarget() instanceof TextInputControl) && (mode == Mode.PICK || mode == Mode.TASK)) {
                additions.all();
                e.consume();
                return;
            }
            if (e.getCode() == KeyCode.ESCAPE) {
                if (dialogs.isVisible()) cancelDialog();
                else if (mode != Mode.OVERVIEW) go(Mode.OVERVIEW);
                else home.run();
                e.consume();
            } else if (e.getCode() == KeyCode.F && e.isShortcutDown() && !dialogs.isVisible()) {
                focusInput();
                e.consume();
            }
        });
    }

    void focusInput() { query.requestFocus(); query.selectAll(); }

    Set<Long> onlineSources() {
        return sources.get();
    }

    void open(long id, Path sample) {
        setVisible(true);
        demoRoot = sample;
        incoming = null;
        library.setText(sample != null ? "临时样例库" : "我的文件库");
        if (current.get() != repository) {
            selected = 0;
            data = null;
            drafts.clear();
            tasks.clear();
        }
        selectSpace(id == 0 ? selected : id);
        focusInput();
    }

    private void selectSpace(long id) {
        tasks.cancel();
        additions.cancel();
        mode = Mode.OVERVIEW;
        batch = null;
        selected = id;
        category = -1;
        tag = null;
        board = false;
        loading = true;
        query.clear();
        loading = false;
        refresh(false);
    }

    void catalogChanged(boolean lostAccess) {
        tasks.invalidate();
        if (isVisible() && dialogs.isVisible() && !writing && dialogs.lookup(".ws-excerpt") != null) {
            request++;
            dialogs.hide();
            actions.feedback("文件库已更新，请重新核对选择", false);
        }
        additions.cancel();
        if (lostAccess) {
            drafts.clear();
            tasks.forgetReviews();
            tasks.restore();
        }
        refresh(lostAccess);
    }

    void cancelCloud() {
        incoming = null;
        tasks.cancel();
    }

    void refresh(boolean lostAccess) {
        if (!isVisible()) return;
        if (lostAccess) {
            if (menu != null) menu.hide();
            data = null;
            side.getChildren().clear();
            main.getChildren().clear();
            dialogs.hide();
        }
        if (writing || dialogs.isVisible()) {
            changed = true;
            return;
        }
        changed = false;
        repository = current.get();
        if (repository == null) {
            request++;
            main.getChildren().setAll(new Label("文件库尚未就绪，请到文件查找页检查来源"));
            more.setDisable(true);
            return;
        }
        var repo = repository;
        store = new WorkspaceStore(repo, classifier);
        filing.attach(store, repo);
        catalog = new WorkspaceCatalog(repo);
        long id = selected;
        long global = tag != null && tag.global() ? tag.id() : 0;
        if (data == null || data.active() == null || data.active().id() != id) {
            data = null;
            side.getChildren().clear();
            main.getChildren().setAll(new Label("正在读取工作区…"));
        }
        more.setDisable(true);
        var online = sources.get();
        submit(() -> WorkspaceData.load(repo, id, global, online), view -> {
            data = view;
            loading = true;
            picker.getItems().setAll(view.spaces());
            picker.setValue(view.active());
            picker.setDisable(view.active() == null);
            more.setDisable(false);
            loading = false;
            selected = view.active() == null ? 0 : view.active().id();
            if (tag != null && (selected == 0 || !data.view().tags().contains(tag))) tag = null;
            if (category > 0 && (selected == 0 || data.view().categories().stream().noneMatch(c -> c.id() == category))) {
                category = -1;
            }
            selection().members(data.active() == null ? List.of() : data.view().items());
            if (incoming != null) mode = Mode.TASK;
            if (incoming != null || tasks.title().isEmpty() || id != selected || mode == Mode.OVERVIEW) discover();
            if (mode == Mode.TASK && query.getText().isEmpty()) {
                loading = true;
                query.setText(tasks.title());
                loading = false;
            }
            if (mode == Mode.PICK) {
                additions.open();
                additions.filter(query.getText());
                return;
            }
            render();
        });
    }

    private void render() {
        side.getChildren().clear();
        if (data == null) return;
        shortcut("概览", "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z", Mode.OVERVIEW);
        if (data.active() != null) {
            nav("全部文件", -1, null, null);
            shortcut("重点文件", WorkspaceOverview.STAR, Mode.STARS);
        }
        long fresh = tasks.newCount(selection(), false);
        shortcut("智能推荐" + (fresh > 0 ? "  ·  " + fresh : ""), Icon.MESSAGE, Mode.TASK);
        shortcut(addTitle(), "M12 5v14M5 12h14", Mode.PICK);
        if (data.active() != null) {
            filing.sidebar(side);
            nav("未分类", 0, null, null);
            long pending = data.checks().stream().filter(c -> c.pending()).count();
            long unavailable = data.checks().stream()
                    .filter(c -> c.state() == ExportReview.State.UNAVAILABLE).count();
            String label = pending > 0 ? "待复核  ·  " + pending
                    : unavailable > 0 ? "暂无法核对  ·  " + unavailable : "导出复核";
            var review = button(label, "ws-review", this::reviewExports);
            review.setId("ws-review");
            review.setGraphic(Icon.line("M4 13l5 5L20 6", 15));
            review.setMaxWidth(Double.MAX_VALUE);
            if (pending > 0) review.getStyleClass().add("ws-pending");
            side.getChildren().add(review);
            section("分类", () -> dialogs.category(null, 0));
            for (var c : data.view().categories()) nav(c.name(), c.id(), null, c);
            for (long scope : new long[]{selected, 0}) {
                section(scope == 0 ? "全局标签" : "工作区标签", () -> dialogs.tag(null, scope));
                for (var t : data.view().tags()) if (t.workspaceId() == scope && !t.content()) nav(t.name(), -1, t, null);
            }
            if (data.view().tags().stream().anyMatch(Tag::content)) {
                var labelTags = new Label("内容标签");
                labelTags.getStyleClass().add("source-muted");
                var heading = line(0,labelTags);
                heading.getStyleClass().add("ws-section");
                side.getChildren().add(heading);
                for (var t : data.view().tags()) if (t.content()) nav(t.name(), -1, t, null);
            }
        }
        renderFiles();
    }

    private void reviewExports() {
        var repo = repository;
        long id = data.active().id();
        var online = sources.get();
        var review = new ExportReview(repo);
        changed = true;
        runBusy(() -> review.check(id, online), checks -> {
            if (data == null) refresh(false);
            else new ReviewDialog(this, dialogs, review).show(checks);
        });
    }

    void exportCompleted() {
        changed = true;
    }

    private void section(String title, Runnable create) {
        var heading = new Label(title);
        heading.getStyleClass().add("source-muted");
        heading.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(heading, Priority.ALWAYS);
        var add = Icon.button("新建" + title, "M12 5v14M5 12h14");
        add.setTooltip(new Tooltip(add.getAccessibleText()));
        add.setOnAction(e -> create.run());
        var row = line(6, heading, add);
        row.getStyleClass().add("ws-section");
        side.getChildren().add(row);
    }

    private void nav(String name, long id, Tag mark, Category group) {
        var link = button(name, "ws-link", () -> {
            if (mode == Mode.PICK) additions.cancel();
            if (mode != Mode.FILES) {
                loading = true;
                query.clear();
                loading = false;
            }
            mode = Mode.FILES;
            board = false;
            category = id;
            tag = mark;
            if (mark != null && mark.global()) refresh(false);
            else render();
        });
        link.setMinWidth(0);
        link.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(link, Priority.ALWAYS);
        link.setTooltip(new Tooltip(name));
        String symbol = mark != null ? "M12 4H4v8l9 9 8-8zM8 8h.1" : id == -1
                ? "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z" : Icon.FOLDER;
        link.setGraphic(Icon.line(symbol, 15));
        var row = line(1, link);
        row.getStyleClass().add("ws-nav");
        if (group != null && group.parentId() != 0) row.getStyleClass().add("ws-child");
        row.pseudoClassStateChanged(ACTIVE, mode == Mode.FILES && !board && Objects.equals(tag, mark) && category == id);
        if (mark != null || group != null) {
            var options = new Button("•••");
            options.getStyleClass().add("ws-options");
            options.setAccessibleText("管理" + name);
            options.setOnAction(e -> {
                var popup = menu();
                if (group != null) {
                    if (group.parentId() == 0) option(popup, "新建子分类", () -> dialogs.category(null, id));
                    option(popup, "重命名", () -> dialogs.category(group, group.parentId()));
                    option(popup, "删除分类", () -> dialogs.deleteCategory(group));
                } else {
                    option(popup, "重命名", () -> dialogs.tag(mark, mark.workspaceId()));
                    option(popup, "删除标签", () -> dialogs.deleteTag(mark));
                }
                popup.show(options, Side.BOTTOM, 0, 3);
            });
            row.getChildren().add(options);
        }
        if (mark != null || id >= 0) files.target(row, id, mark);
        side.getChildren().add(row);
    }

    private void renderFiles() {
        if (data == null) return;
        send.setVisible(mode == Mode.OVERVIEW || mode == Mode.TASK || mode == Mode.ACTIVITY);
        query.setPromptText(send.isVisible() ? "描述要做的事，回车查找资料" :
                mode == Mode.PICK ? "搜索文件名或文件夹" : "搜索工作区文件");
        query.setAccessibleText(query.getPromptText());
        if (mode == Mode.PICK || mode == Mode.TASK) {
            additions.show(main, mode == Mode.TASK);
            return;
        }
        if (data.active() == null) {
            var title = new Label("新建你的第一个工作区");
            title.getStyleClass().add("heading");
            var intro = new VBox(16, title, new Label("把不同文件夹的资料放在一起，保留原文件的位置。"),
                    button("新建工作区", "source-primary", () -> dialogs.workspace(null)),
                    button("从任务中挑选资料", "ws-toggle", () -> go(Mode.TASK)));
            intro.setAlignment(Pos.CENTER);
            VBox.setVgrow(intro, Priority.ALWAYS);
            main.getChildren().setAll(intro);
            return;
        }
        if (mode == Mode.OVERVIEW || mode == Mode.ACTIVITY) {
            main.getChildren().clear();
            if (batch != null && mode == Mode.OVERVIEW) main.getChildren().add(receipt());
            main.getChildren().add(overview.view(mode == Mode.ACTIVITY));
            main.getChildren().add(filing.status());
            return;
        }
        var rows = data.filter(category, tag, query.getText()).stream()
                .filter(item -> mode != Mode.STARS || item.starred()).toList();
        boolean global = tag != null && tag.global();
        String title = mode == Mode.STARS ? "重点文件" : board ? "按任务查看" : tag != null ? (global ? "跨工作区 · " : "") + tag.name()
                : category == -1 ? "全部文件" : category == 0 ? "未分类" : data.view().categories().stream()
                .filter(c -> c.id() == category).map(c -> WorkspaceData.title(data.view(), c)).findFirst().orElse("");
        var heading = new Label(title);
        heading.getStyleClass().add("heading");
        heading.setMinWidth(0);
        heading.setTooltip(new Tooltip(title));
        var count = new Label(rows.size() + (global ? " 条关联" : " 份文件"));
        count.getStyleClass().add("source-muted");
        count.setMinWidth(USE_PREF_SIZE);
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var toggle = button(board ? "分类清单" : "任务分栏", "ws-toggle", () -> {
            category = -1;
            tag = null;
            mode = Mode.FILES;
            board = !board;
            render();
        });
        var add = button("添加文件", "source-primary", this::pick);
        add.setGraphic(Icon.line("M12 5v14M5 12h14", 14));
        var export = button("导出", "ws-toggle", () ->
                new ExportDialog(this, dialogs, rows, title, global).select());
        export.setDisable(rows.isEmpty() && data.view().items().isEmpty());
        var top = line(7, heading, count, spacer, toggle, export, add);
        if (!global) top.getChildren().add(4, filing.button());
        if (global) top.getChildren().remove(add);
        Node rowsView = board ? files.board(rows) : files.list(rows, false, global);
        VBox.setVgrow(rowsView, Priority.ALWAYS);
        main.getChildren().setAll(top, rowsView);
        if (!global) main.getChildren().add(filing.status());
    }

    private void spaceMenu() {
        var popup = menu();
        option(popup, "新建工作区", () -> dialogs.workspace(null));
        if (data.active() != null) {
            var active = data.active();
            option(popup, "重命名工作区", () -> dialogs.workspace(active));
            option(popup, "删除工作区", () -> dialogs.deleteWorkspace(active));
        }
        popup.show(more, Side.BOTTOM, 0, 3);
    }

    private ContextMenu menu() {
        if (menu != null) menu.hide();
        menu = new ContextMenu();
        menu.getStyleClass().add("file-menu");
        return menu;
    }

    private static void option(ContextMenu popup, String title, Runnable action) {
        var item = new MenuItem(title);
        item.setOnAction(e -> action.run());
        popup.getItems().add(item);
    }

    void saveFile(Item item, long id, Set<Long> tags) {
        var service = catalog;
        save(() -> service.edit(item, id, tags), "已更新分类和标签");
    }

    @FunctionalInterface interface Write { void run() throws Exception; }

    <T> void runBusy(Callable<T> operation, Consumer<T> done) {
        if (writing) return;
        writing = true;
        setDisable(true);
        submit(operation, result -> {
            writing = false;
            setDisable(false);
            done.accept(result);
        });
    }

    void save(Write operation, String message) {
        saveSpace(() -> { operation.run(); return null; }, message);
    }

    void saveSpace(Callable<Long> operation, String message) {
        changed = true;
        runBusy(operation, id -> {
            dialogs.hide();
            if (id != null) selectSpace(id);
            else refresh(false);
            actions.feedback(message, false);
        });
    }

    <T> void submit(Callable<T> operation, Consumer<T> done) {
        int ticket = ++request;
        worker.execute(() -> {
            try {
                var value = operation.call();
                Platform.runLater(() -> {
                    if (ticket == request && isVisible()) done.accept(value);
                });
            } catch (Exception error) {
                Platform.runLater(() -> {
                    if (ticket != request || !isVisible()) return;
                    writing = false;
                    setDisable(false);
                    String reason = error instanceof IllegalArgumentException || error instanceof IOException
                            || error instanceof CancellationException ? error.getMessage() : "工作区暂时不可用，请重试";
                    if (error instanceof SQLException) {
                        LoggerFactory.getLogger(WorkspacePage.class).warn("工作区操作失败", error);
                    }
                    if (dialogs.isVisible()) dialogs.error(reason);
                    else {
                        actions.feedback(reason, true);
                        main.getChildren().setAll(button("重新读取工作区", "source-link", () -> refresh(false)));
                    }
                });
            }
        });
    }

    void cancelDialog() {
        if (writing) return;
        request++;
        dialogs.hide();
        if (changed) refresh(false);
    }

    static Button button(String title, String style, Runnable click) {
        var b = new Button(title);
        b.setMinWidth(USE_PREF_SIZE);
        b.getStyleClass().add(style);
        b.setOnAction(e -> click.run());
        return b;
    }

    void leave() {
        request++;
        tasks.cancel();
        additions.cancel();
        if (menu != null) menu.hide();
        dialogs.hide();
        setVisible(false);
        data = null;
        main.getChildren().clear();
        side.getChildren().clear();
    }

    @Override public void close() { leave(); tasks.close(); files.close(); }
}
