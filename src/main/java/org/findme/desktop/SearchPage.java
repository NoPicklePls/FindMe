package org.findme.desktop;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.findme.ai.CloudAssistant.SearchProposal;
import org.findme.search.SearchFilter;
import org.findme.storage.ScanRepository;
import org.findme.workspace.FileClassifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/** 检索和扫描在不同线程执行。用户库与样例库从不共用数据库。 */
final class SearchPage extends StackPane implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SearchPage.class);
    private final TextField query = new TextField();
    private final VBox content = new VBox();
    private final ComboBox<String> scope = new ComboBox<>();
    private final SearchFilters filters = new SearchFilters();
    private final CombinedSearch combined = new CombinedSearch(this::schedule, this::ordinarySearch);
    private final ResultActions actions = new ResultActions(this::repository);
    private final SearchResults results = new SearchResults(actions, this::focusInput);
    private final PauseTransition delay = new PauseTransition(Duration.millis(200));
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final OrganizePanel organize;
    private final SourceController sources;
    private final SourceManager manager;
    private final WorkspacePage workspace;
    private volatile DemoLibrary examples;
    private volatile long revision;
    private boolean demo;
    private boolean syncing;
    private Set<Long> active = Set.of();

    SearchPage(WindowFrame frame, Runnable back, SourceController sources, CloseBehavior closeBehavior,
               FileClassifier classifier) {
        getStyleClass().add("search-page");
        getStylesheets().add(getClass().getResource("file-actions.css").toExternalForm());
        var home = Icon.button("返回 FindMe 首页", "M15 5l-7 7 7 7");
        home.setText("FindMe");
        home.getStyleClass().add("brand");
        home.setOnAction(event -> back.run());
        var bar = searchBar();
        bar.visibleProperty().bind(combined.visibleProperty().not());
        bar.managedProperty().bind(bar.visibleProperty());
        var slot = new StackPane(bar, combined);
        slot.maxWidthProperty().bind(bar.maxWidthProperty());
        var header = frame.header(home, slot);
        header.setMinHeight(USE_PREF_SIZE);
        results.setMinHeight(0);
        content.getChildren().addAll(header, results);
        getChildren().add(content);
        VBox.setVgrow(results, Priority.ALWAYS);
        filters.attach(this, slot, this::schedule);
        this.sources = sources;
        manager = new SourceManager(sources, closeBehavior, this::setDemo, this::focusInput);
        organize = new OrganizePanel(worker, actions, this::focusInput, classifier);
        workspace = new WorkspacePage(frame, worker, this::repository, actions, back, () -> enter(false),
                () -> demo ? null : active, classifier);
        getChildren().addAll(manager, organize, workspace);
        organize.onManage(id -> showWorkspace(id));
        actions.attach(this, content, manager, organize, this::openOrganizer);
        actions.blockWhileConfirming(workspace);
        results.onOrganize(row -> openOrganizer(OrganizePanel.Tab.DUPLICATES, row));
        results.libraryButton().setOnAction(e -> manager.open(demo));
        setOnKeyPressed(event -> {
            if (manager.isVisible() || organize.isVisible() || workspace.isVisible() || actions.confirming()) return;
            if (event.getCode() == KeyCode.ESCAPE && !results.collapse()) back.run();
            if (event.isShortcutDown() && event.getCode() == KeyCode.F) focusInput();
        });

        delay.setOnFinished(event -> search());
        query.textProperty().addListener((o, old, value) -> schedule());
        scope.valueProperty().addListener((o, old, value) -> schedule());
        query.setOnAction(event -> search());
        query.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.DOWN && !event.isShortcutDown() && !event.isAltDown()) {
                if (delay.getStatus() == javafx.animation.Animation.Status.RUNNING) search();
                results.focusList();
                event.consume();
            }
        });
        results.message("正在打开个人文件库…");
        sources.observe(this::catalogChanged, this::progress);
    }

    void focusInput() {
        if (workspace.isVisible()) { workspace.focusInput(); return; }
        if (combined.isVisible()) { combined.focusInput(); return; }
        query.requestFocus();
        query.selectAll();
    }

    void apply(SearchProposal proposal) {
        syncing = true;
        combined.fill(proposal);
        syncing = false;
        search();
        focusInput();
    }

    void ordinarySearch() {
        if (!combined.isVisible()) return;
        combined.setVisible(false);
        search();
        focusInput();
    }

    void enter(boolean manage) {
        actions.hideMenu();
        if (manage) showWorkspace(0);
        else {
            workspace.leave();
            content.setVisible(true);
            focusInput();
        }
    }

    private void showWorkspace(long id) {
        content.setVisible(false);
        workspace.open(id, demo);
    }

    private void openOrganizer(OrganizePanel.Tab tab, LibrarySearch.Result row) {
        var library = repository();
        if (library == null || delay.getStatus() == javafx.animation.Animation.Status.RUNNING) {
            actions.feedback("文件库或搜索结果尚未就绪，请稍后再试", true);
            return;
        }
        organize.open(library, demo ? examples.root() : null, results.rows(), row, tab);
    }

    private ScanRepository repository() {
        if (demo) return examples == null ? null : examples.repository();
        return sources.library() == null || !sources.problem().isEmpty() ? null : sources.library().repository();
    }

    private void setDemo(boolean enabled) {
        if (enabled == demo) return;
        demo = enabled;
        syncing = true;
        query.setText(demo ? "线程池" : "");
        scope.setValue(demo ? "正文" : "全部");
        filters.locations(locations(), true);
        syncing = false;
        progress();
        search();
    }

    private List<String> locations() {
        return demo ? List.of("课程资料", "参考文献", "我的笔记")
                : sources.sources().stream().map(LocalLibrary.Source::name).toList();
    }

    private void progress() {
        int busy = sources.busyCount();
        String label = demo ? "样例库" : "我的文件库 · " + sources.sources().size() + " 个来源";
        if (busy > 0) label += " · " + busy + " 个更新中";
        results.libraryButton().setText(label + "  ›");
        manager.updateProgress();
    }

    private void catalogChanged() {
        syncing = true;
        filters.locations(locations(), false);
        syncing = false;
        manager.update();
        progress();
        if (demo) return;
        var online = sources.sources().stream().filter(LocalLibrary.Source::online)
                .map(LocalLibrary.Source::id).collect(Collectors.toSet());
        boolean lostAccess = !online.containsAll(active) || !sources.problem().isEmpty();
        if (lostAccess) organize.updated(List.of());
        boolean preserve = !lostAccess && !active.isEmpty();
        active = online;
        workspace.refresh(lostAccess);
        search(preserve);
    }

    void setControlsOpacity(double opacity) {
        content.setOpacity(opacity);
        workspace.setOpacity(opacity);
    }

    private HBox searchBar() {
        query.setPromptText("搜索文件名或正文");
        query.setAccessibleText("搜索关键词");
        HBox.setHgrow(query, Priority.ALWAYS);
        var clear = Icon.button("清空搜索", "M6 6l12 12M6 18 18 6");
        clear.getStyleClass().add("clear");
        clear.visibleProperty().bind(query.textProperty().isNotEmpty());
        clear.setOnAction(event -> {
            query.clear();
            query.requestFocus();
        });
        scope.setAccessibleText("搜索范围");
        scope.getStyleClass().add("scope");
        scope.getItems().addAll("正文", "文件名", "全部");
        scope.setValue("全部");
        var bar = new HBox(7, Icon.line(Icon.SEARCH, 18), query, clear, scope, filters.button());
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("search-bar");
        bar.maxWidthProperty().bind(Bindings.min(720, widthProperty().multiply(0.56)));
        return bar;
    }

    private void schedule() {
        if (syncing) return;
        revision++;
        delay.playFromStart();
    }

    private void search() {
        search(false);
    }

    private void search(boolean preserve) {
        delay.stop();
        long request = ++revision;
        if (!demo && !sources.problem().isEmpty()) {
            results.message("文件库不可用，请打开来源管理重试");
            return;
        }
        if (!demo && sources.sources().isEmpty()) {
            results.welcome(() -> manager.chooseFolder(false), () -> setDemo(true));
            return;
        }
        boolean sample = demo;
        boolean advanced = combined.isVisible();
        String text = advanced ? combined.text() : query.getText();
        String requiredName = advanced ? combined.requiredName() : "";
        var mode = advanced ? (combined.hasBody() ? LibrarySearch.Scope.CONTENT : LibrarySearch.Scope.NAME)
                : switch (scope.getValue()) {
            case "正文" -> LibrarySearch.Scope.CONTENT;
            case "文件名" -> LibrarySearch.Scope.NAME;
            default -> LibrarySearch.Scope.ALL;
        };
        if (mode != LibrarySearch.Scope.NAME && text.codePointCount(0, text.length()) > 256) {
            results.message("正文查询最多输入 256 个字符");
            return;
        }
        SearchFilter filter;
        try {
            filter = advanced ? combined.filter() : filters.filter();
        } catch (IllegalArgumentException e) {
            results.message(e.getMessage());
            return;
        }
        String location = advanced ? "" : filters.location();
        if (!preserve) results.message(sample ? "正在查询样例库…" : "正在查找…");
        worker.execute(() -> {
            if (request != revision) return;
            try {
                if (sample && examples == null) examples = DemoLibrary.open();
                var rows = sample ? examples.search(text, mode, filter, location, requiredName)
                        : LibrarySearch.personal(sources.library(), text, mode, filter, location, requiredName,
                                () -> request != revision);
                Platform.runLater(() -> {
                    // 快速连续输入时，不让较早提交的结果覆盖当前查询。
                    if (revision != request) return;
                    if (!sample && rows.isEmpty() && sources.busyCount() > 0) {
                        results.message("正在更新文件库…");
                    } else if (!sample && rows.isEmpty()
                            && sources.sources().stream().noneMatch(s -> s.online() && !s.paused())) {
                        results.message("来源已暂停或离线，请检查文件来源");
                    } else results.show(rows);
                    organize.updated(rows);
                });
            } catch (CancellationException ignored) {
                // 用户已修改搜索条件，后续任务会更新界面。
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                LOG.error("桌面离线查询失败", e);
                Platform.runLater(() -> {
                    if (revision == request) results.message("查询失败，按回车重试");
                });
            }
        });
    }

    @Override
    public void close() {
        delay.stop();
        revision++;
        organize.close();
        workspace.close();
        results.close();
        actions.close();
        worker.execute(() -> {
            try {
                if (examples != null) examples.close();
            } catch (IOException e) {
                LOG.warn("桌面样例清理未完成", e);
            }
        });
        worker.shutdown();
    }
}
