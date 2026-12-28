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
    private final SmartControls smart;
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
               FileClassifier classifier, CloudPanel cloud) {
        smart = new SmartControls(cloud, proposal -> {
            if (proposal != null) {
                syncing = true;
                filters.clearSuggested();
                filters.apply(proposal.extension(), proposal.modifiedWithinDays());
                syncing = false;
            }
            search();
        });
        cloud.onSettingsChanged(smart::cancel);
        getStyleClass().add("search-page");
        getStylesheets().add(getClass().getResource("file-actions.css").toExternalForm());
        var home = Icon.button("返回 FindMe 首页", "M15 5l-7 7 7 7");
        home.setText("FindMe");
        home.getStyleClass().add("brand");
        home.setOnAction(event -> back.run());
        var bar = searchBar();
        var header = frame.header(home, bar);
        header.setMinHeight(USE_PREF_SIZE);
        results.setMinHeight(0);
        content.getChildren().addAll(header, smart, results);
        getChildren().add(content);
        VBox.setVgrow(results, Priority.ALWAYS);
        filters.attach(this, bar, () -> {
            if (!syncing) smart.filterEdited();
            schedule();
        });
        this.sources = sources;
        manager = new SourceManager(sources, closeBehavior, this::setDemo, this::focusInput);
        organize = new OrganizePanel(worker, actions, this::focusInput, classifier);
        organize.filing = cloud.filing;
        workspace = new WorkspacePage(frame, worker, this::repository, actions, back, () -> enter(false),
                () -> demo ? null : active, classifier, cloud.filing);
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
        query.textProperty().addListener((o, old, value) -> {
            if (smart.toggle.isSelected() && !syncing) {
                smart.edit();
                filters.clearSuggested();
            }
            schedule();
        });
        smart.toggle.setOnAction(e -> {
            smart.edit();
            filters.clearSuggested();
            search();
            query.requestFocus();
        });
        scope.valueProperty().addListener((o, old, value) -> schedule());
        query.setOnAction(event -> {
            if (smart.toggle.isSelected()) smart.submit(query.getText().strip());
            else search();
        });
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
        query.requestFocus();
        query.selectAll();
    }

    void smartSearch(String text) {
        syncing = true;
        filters.locations(locations(), true);
        scope.setValue("全部");
        smart.toggle.setSelected(true);
        query.setText(text);
        syncing = false;
        smart.submit(text);
        focusInput();
    }

    void cancelCloud() { smart.cancel(); }

    void ordinarySearch() {
        if (!smart.toggle.isSelected()) return;
        smart.toggle.setSelected(false);
        smart.edit();
        syncing = true;
        query.clear();
        filters.locations(locations(), true);
        syncing = false;
        search();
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
        smart.cancel();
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
        smart.filterEdited();
        demo = enabled;
        syncing = true;
        if (!smart.toggle.isSelected()) query.setText(demo ? "线程池" : "");
        scope.setValue(demo ? "正文" : "全部");
        filters.locations(locations(), !smart.toggle.isSelected());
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
        smart.filterEdited();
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
        scope.visibleProperty().bind(smart.toggle.selectedProperty().not());
        scope.managedProperty().bind(scope.visibleProperty());
        query.setMinWidth(0);
        scope.setAccessibleText("搜索范围");
        scope.getStyleClass().add("scope");
        scope.getItems().addAll("正文", "文件名", "全部");
        scope.setValue("全部");
        var bar = new HBox(7, Icon.line(Icon.SEARCH, 18), query, clear, scope, smart.toggle, filters.button());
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
        var plan = smart.plan();
        String text = query.getText();
        var mode = smart.toggle.isSelected() ? LibrarySearch.Scope.ALL : switch (scope.getValue()) {
            case "正文" -> LibrarySearch.Scope.CONTENT;
            case "文件名" -> LibrarySearch.Scope.NAME;
            default -> LibrarySearch.Scope.ALL;
        };
        if (plan == null && mode != LibrarySearch.Scope.NAME && text.codePointCount(0, text.length()) > 256) {
            results.message("正文查询最多输入 256 个字符");
            return;
        }
        var filter = filters.filter();
        String location = filters.location();
        var online = active;
        results.ranked(plan != null);
        if (!preserve && !smart.processing()) results.message(sample ? "正在查询样例库…" : "正在查找…");
        worker.execute(() -> {
            if (request != revision) return;
            try {
                if (sample && examples == null) examples = DemoLibrary.open();
                List<LibrarySearch.Result> rows;
                var source = plan == null ? null : sample ? examples.repository() : sources.library().repository();
                var versions = source == null ? null : source.versions();
                if (plan != null) {
                    rows = SmartSearch.find(source, sample ? examples.root() : null, online, location, filter,
                            plan, () -> request != revision);
                } else {
                    rows = sample ? examples.search(text, mode, filter, location)
                            : LibrarySearch.personal(sources.library(), text, mode, filter, location, () -> request != revision);
                }
                Platform.runLater(() -> {
                    // 快速连续输入时，不让较早提交的结果覆盖当前查询。
                    if (revision != request) return;
                    if (!sample && rows.isEmpty() && sources.busyCount() > 0) {
                        results.message("正在更新文件库…");
                    } else if (!sample && rows.isEmpty()
                            && sources.sources().stream().noneMatch(s -> s.online() && !s.paused())) {
                        results.message("来源已暂停或离线，请检查文件来源");
                    } else if (plan != null) {
                        smart.present(text, rows, expanded -> worker.submit(() ->
                                SmartSearch.find(source, sample ? examples.root() : null, online, location, filter,
                                        expanded, () -> revision != request)).get(), () -> {
                            try {
                                if (revision != request || !versions.equals(source.versions()))
                                    throw new CancellationException();
                            } catch (java.sql.SQLException e) { throw new CancellationException(); }
                        }, candidates -> {
                            if (revision != request) return;
                            results.showRanked(candidates, organize::updated);
                        });
                        return;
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
        smart.close();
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
