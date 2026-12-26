package org.findme.desktop;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 所有磁盘操作由同一个后台线程按顺序完成。界面只负责取参数和显示结果。 */
final class SearchPage extends StackPane implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SearchPage.class);
    private final TextField query = new TextField("线程池");
    private final VBox content = new VBox();
    private final ComboBox<String> scope = new ComboBox<>();
    private final SearchFilters filters = new SearchFilters();
    private final SearchResults results = new SearchResults();
    private final PauseTransition delay = new PauseTransition(Duration.millis(200));
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private DemoLibrary library;
    private long revision;

    SearchPage(WindowFrame frame, Runnable back) {
        getStyleClass().add("search-page");
        var home = Icon.button("返回 FindMe 首页", "M15 5l-7 7 7 7");
        home.setText("FindMe");
        home.getStyleClass().add("brand");
        home.setOnAction(event -> back.run());
        var bar = searchBar();
        var header = frame.header(home, bar);
        header.setMinHeight(USE_PREF_SIZE);
        results.setMinHeight(0);
        content.getChildren().addAll(header, results);
        getChildren().add(content);
        VBox.setVgrow(results, Priority.ALWAYS);
        filters.attach(this, bar, this::schedule);
        setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE && !results.collapse()) back.run();
            if (event.isShortcutDown() && event.getCode() == KeyCode.F) focusInput();
        });

        delay.setOnFinished(event -> search());
        query.textProperty().addListener((o, old, value) -> schedule());
        scope.valueProperty().addListener((o, old, value) -> schedule());
        query.setOnAction(event -> search());
        search();
    }

    void focusInput() {
        query.requestFocus();
        query.selectAll();
    }

    void setControlsOpacity(double opacity) {
        content.setOpacity(opacity);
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
        scope.getSelectionModel().selectFirst();
        var bar = new HBox(7, Icon.line(Icon.SEARCH, 18), query, clear, scope, filters.button());
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("search-bar");
        bar.maxWidthProperty().bind(Bindings.min(720, widthProperty().multiply(0.56)));
        return bar;
    }

    private void schedule() {
        revision++;
        delay.playFromStart();
    }

    private void search() {
        delay.stop();
        long request = ++revision;
        String text = query.getText();
        var mode = switch (scope.getValue()) {
            case "正文" -> DemoLibrary.Scope.CONTENT;
            case "文件名" -> DemoLibrary.Scope.NAME;
            default -> DemoLibrary.Scope.ALL;
        };
        if (mode != DemoLibrary.Scope.NAME && text.codePointCount(0, text.length()) > 256) {
            results.message("正文查询最多输入 256 个字符");
            return;
        }
        var filter = filters.filter();
        String location = filters.location();
        results.message(request == 1 ? "正在准备离线样例…" : "正在查找…");
        worker.execute(() -> {
            try {
                if (library == null) library = DemoLibrary.open();
                var rows = library.search(text, mode, filter, location);
                Platform.runLater(() -> {
                    // 快速连续输入时，不让较早提交的结果覆盖当前查询。
                    if (revision == request) results.show(rows);
                });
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
        worker.execute(() -> {
            try {
                if (library != null) library.close();
            } catch (IOException e) {
                LOG.warn("桌面样例清理未完成", e);
            }
        });
        worker.shutdown();
    }
}
