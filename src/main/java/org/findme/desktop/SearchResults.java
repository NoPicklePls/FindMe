package org.findme.desktop;

import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.geometry.Insets;
import javafx.scene.layout.Region;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.control.skin.ListViewSkin;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.findme.desktop.FileActions.Action;
import org.findme.desktop.LibrarySearch.Result;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** 左边每个文件一行，右边只展示检索服务返回的属性与段落。 */
final class SearchResults extends HBox implements AutoCloseable {
    private final FileTypeIcons icons = new FileTypeIcons();
    private final ResultActions actions;
    private final ListView<Result> files = new ListView<>();
    private final Label count = label("0", "count");
    private final Button library = new Button("我的文件库", Icon.line(Icon.FOLDER, 17));
    private final Button order = new Button("最新修改", Icon.line(Icon.DOWN, 15));
    private final Button more = new Button();
    private final Button organize = new Button("整理");
    private final VBox list = new VBox();
    private final VBox preview = new VBox(14);
    private final Button expand = Icon.button("放大详情", "M4 10V4h6m4 0h6v6M4 14v6h6m4 0h6v-6");
    private boolean newestFirst = true;
    private boolean replacing;
    private boolean userSelected;
    private List<Result> rows = List.of();

    SearchResults(ResultActions actions, Runnable focusInput) {
        this.actions = actions;
        getStyleClass().add("results");
        var headline = new HBox(9, label("搜索结果", "heading"), count);
        headline.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(headline, Priority.ALWAYS);
        order.getStyleClass().add("sort");
        order.setOnAction(event -> {
            newestFirst = !newestFirst;
            order.setText(newestFirst ? "最新修改" : "最早修改");
            order.setGraphic(Icon.line(newestFirst ? Icon.DOWN : Icon.UP, 15));
            int current = files.getSelectionModel().getSelectedIndex();
            replaceItems(current < 0 ? 0 : rows.size() - 1 - current, true);
        });
        organize.getStyleClass().add("organize-button");
        organize.setTooltip(new Tooltip("精确查重、查找相似版本或管理工作区"));
        var tools = new HBox(4, headline, organize, order);
        tools.setAlignment(Pos.CENTER_LEFT);
        tools.getStyleClass().add("list-title");
        files.setId("file-results");
        files.setAccessibleText("搜索结果");
        files.setFixedCellSize(76);
        files.setCellFactory(view -> new ResultCell(icons, actions));
        files.setSkin(new ResultListSkin(files));
        files.getSelectionModel().selectedItemProperty().addListener((o, old, row) -> {
            if (!replacing) {
                userSelected = row != null;
                details(row);
            }
        });
        files.addEventFilter(KeyEvent.KEY_PRESSED, event -> keyboard(event, focusInput));
        files.addEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, event -> {
            var selected = files.getSelectionModel().getSelectedItem();
            if (event.isKeyboardTrigger() && selected != null) {
                actions.menu(selected, false).show(files, event.getScreenX(), event.getScreenY());
                event.consume();
            }
        });
        VBox.setVgrow(files, Priority.ALWAYS);
        library.getStyleClass().add("library-link");
        library.setAccessibleText("管理文件来源");
        library.setId("manage-sources");
        more.setId("smart-more");
        more.setMaxWidth(Double.MAX_VALUE);
        more.setVisible(false);
        more.managedProperty().bind(more.visibleProperty());
        VBox.setMargin(more, new Insets(8, 0, 8, 0));
        // 先让文件列表使用可用空间。短列表的余量留在按钮下方，文件库入口仍贴底。
        var space = new Region();
        VBox.setVgrow(space, Priority.SOMETIMES);
        files.setMinHeight(0);
        list.getChildren().addAll(tools, files, more, space, library);
        list.prefWidthProperty().bind(widthProperty().multiply(0.38));
        list.setMinWidth(USE_PREF_SIZE);
        list.managedProperty().bind(list.visibleProperty());
        expand.getStyleClass().add("expand");
        expand.setOnAction(event -> list.setVisible(!list.isVisible()));
        list.visibleProperty().addListener((o, old, shown) -> {
            expand.setAccessibleText(shown ? "放大详情" : "还原详情");
            expand.setGraphic(Icon.line(shown ? "M4 10V4h6m4 0h6v6M4 14v6h6m4 0h6v-6"
                    : "M10 4v6H4m10-6v6h6M4 14h6v6m4 0v-6h6", 18));
        });
        preview.getStyleClass().add("preview");
        preview.setMinWidth(0);
        HBox.setHgrow(preview, Priority.ALWAYS);
        getChildren().addAll(list, preview);
    }

    private static final class ResultListSkin extends ListViewSkin<Result> {
        ResultListSkin(ListView<Result> files) {
            super(files);
        }

        @Override
        protected VirtualFlow<ListCell<Result>> createVirtualFlow() {
            return new VirtualFlow<>() {
                @Override
                public void scrollToTop(int index) {
                    // 直接定位到列表末端，避免 JavaFX 21 在大列表中按行估算时停在倒数第二项。
                    if (index > 0 && index == getCellCount() - 1) setPosition(1);
                    else super.scrollToTop(index);
                }
            };
        }
    }

    Button libraryButton() {
        return library;
    }

    void onOrganize(java.util.function.Consumer<Result> open) {
        organize.setOnAction(e -> open.accept(files.getSelectionModel().getSelectedItem()));
    }

    List<Result> rows() {
        return rows;
    }

    void focusList() {
        collapse();
        files.requestFocus();
        if (!rows.isEmpty()) {
            files.getSelectionModel().selectFirst();
            files.scrollTo(0);
        }
    }

    private void keyboard(KeyEvent event, Runnable focusInput) {
        var row = files.getSelectionModel().getSelectedItem();
        if (event.isAltDown()) return;
        if (event.getCode() == KeyCode.UP && files.getSelectionModel().getSelectedIndex() <= 0) {
            focusInput.run();
        } else if (row != null && event.getCode() == KeyCode.ENTER) {
            actions.execute(row, event.isShortcutDown() ? Action.REVEAL : Action.OPEN);
        } else if (row != null && event.isShortcutDown() && event.getCode() == KeyCode.C) {
            actions.execute(row, event.isShiftDown() ? Action.COPY_NAME : Action.COPY_PATH);
        } else return;
        event.consume();
    }

    void welcome(Runnable add, Runnable demo) {
        message("还没有添加文件夹");
        var choose = new Button("添加文件夹", Icon.line("M12 4v16M4 12h16", 16));
        choose.getStyleClass().add("source-primary");
        choose.setOnAction(e -> add.run());
        var examples = new Button("体验样例库");
        examples.getStyleClass().add("source-link");
        examples.setOnAction(e -> demo.run());
        var actions = new HBox(12, choose, examples);
        actions.setAlignment(Pos.CENTER);
        var intro = new VBox(13, Icon.line(Icon.FOLDER, 35), label("添加第一个文件来源", "heading"),
                label("只查找你授权的文件夹，默认仅读取文件信息。", "secondary"), actions);
        intro.setAlignment(Pos.CENTER);
        preview.getChildren().setAll(intro);
    }

    private void clearMore() {
        more.setVisible(false);
        more.setOnAction(null);
        files.setMaxHeight(Double.MAX_VALUE);
    }

    void showRanked(List<Result> candidates, java.util.function.Consumer<List<Result>> updated) {
        var primary = candidates.stream().filter(r -> !r.weak()).toList();
        clearMore();
        if (primary.size() != candidates.size()) {
            more.setVisible(true);
            more.setGraphic(Icon.line(Icon.DOWN, 16));
            more.setTooltip(new Tooltip("另有 " + (candidates.size() - primary.size()) + " 项可能相关"));
            more.setOnAction(e -> {
                boolean expand = rows == primary;
                displayGroup(expand ? candidates : primary, expand);
                updated.accept(rows);
            });
        }
        displayGroup(primary, false);
        updated.accept(rows);
    }

    private void displayGroup(List<Result> group, boolean expanded) {
        if (more.isVisible()) {
            more.setText(expanded ? "收起其他可能结果" : "展开其他可能结果");
            more.getGraphic().setRotate(expanded ? 180 : 0);
            files.setMaxHeight(Math.max(1, group.size()) * files.getFixedCellSize());
        }
        show(group);
        if (group.isEmpty() && more.isVisible()) {
            files.setPlaceholder(label("暂无高相关结果", "secondary"));
            preview.getChildren().setAll(label("展开其他可能结果查看更多文件", "secondary"));
        }
    }

    void message(String text) {
        clearMore();
        actions.hideMenu();
        files.setPlaceholder(label(text, "secondary"));
        userSelected = false;
        rows = List.of();
        files.setItems(FXCollections.emptyObservableList());
        count.setText("0");
        order.setDisable(true);
        collapse();
        details(null);
    }

    void ranked(boolean smart) {
        if (!smart) clearMore();
        if (order.isVisible() == !smart) return;
        order.setVisible(!smart);
        order.setManaged(!smart);
        newestFirst = true;
        order.setText("最新修改");
        order.setGraphic(Icon.line(Icon.DOWN, 15));
    }

    void show(List<Result> rows) {
        files.setPlaceholder(label("没有匹配的文件", "secondary"));
        this.rows = rows;
        var ordered = newestFirst ? rows : rows.reversed();
        var selected = files.getSelectionModel().getSelectedItem();
        count.setText(Integer.toString(rows.size()));
        order.setDisable(rows.size() < 2);
        if (rows.isEmpty()) {
            files.setItems(FXCollections.emptyObservableList());
            collapse();
            preview.getChildren().setAll(label("试试其他关键词或调整筛选条件", "secondary"));
        } else {
            // 后台更新时优先保持当前选项，文件已移除再选第一项。
            int index = files.getSelectionModel().getSelectedIndex();
            if (!order.isVisible() && !userSelected) index = 0;
            else if (selected != null && (index < 0 || index >= ordered.size()
                    || !ordered.get(index).file().path().equals(selected.file().path()))) {
                index = -1;
                for (int i = 0; i < ordered.size(); i++) {
                    if (ordered.get(i).file().path().equals(selected.file().path())) {
                        index = i;
                        break;
                    }
                }
            }
            replaceItems(Math.max(0, index), index < 0);
        }
    }

    private void replaceItems(int index, boolean scroll) {
        var old = files.getSelectionModel().getSelectedItem();
        replacing = true;
        try {
            // 后台已生成不可变列表。这里只换视图，排序也无需复制全部结果。
            files.getSelectionModel().clearSelection();
            files.setItems(FXCollections.observableList(newestFirst ? rows : rows.reversed()));
            files.getSelectionModel().select(index);
            if (scroll) files.scrollTo(index);
        } finally {
            replacing = false;
        }
        var selected = files.getSelectionModel().getSelectedItem();
        if (old == null || !old.equals(selected)) details(selected);
    }

    boolean collapse() {
        if (list.isVisible()) return false;
        list.setVisible(true);
        return true;
    }

    private void details(Result row) {
        preview.getChildren().clear();
        if (row == null) {
            preview.setAlignment(Pos.CENTER);
            if (!files.getItems().isEmpty()) preview.getChildren().add(label("请选择文件", "secondary"));
            return;
        }

        preview.setAlignment(Pos.TOP_LEFT);
        var file = row.file();
        var location = label(row.folder(), "secondary");
        location.setTooltip(new Tooltip(file.path().toString()));
        var heading = new VBox(4, label(file.fileName(), "file-title"), location);
        if (!row.reason().isEmpty()) {
            var why = label(row.reason(), "source-link");
            why.setTooltip(new Tooltip(row.reason()));
            heading.getChildren().add(why);
        }
        heading.setMinWidth(0);
        HBox.setHgrow(heading, Priority.ALWAYS);
        var hits = row.hits();
        var mode = label(hits.isEmpty() ? "文件信息" : "命中段落  " + hits.size(), "mode");
        var header = new HBox(10, heading, mode, expand);
        header.setAlignment(Pos.CENTER_LEFT);

        var content = new VBox(13);
        if (hits.isEmpty()) {
            content.getStyleClass().add("snippet");
            content.getChildren().addAll(info("文件类型", file.extension().isEmpty() ? "无扩展名" : file.extension().toUpperCase(Locale.ROOT)),
                    info("文件大小", size(file.sizeBytes())),
                    info("创建时间", date(file.creationTime(), "yyyy-MM-dd  HH:mm")),
                    info("修改时间", date(file.lastModifiedTime(), "yyyy-MM-dd  HH:mm")));
        } else {
            content.getChildren().add(new SnippetPane(hits));
        }
        var scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        var footer = label(file.extension().toUpperCase(Locale.ROOT) + "    ·    " + size(file.sizeBytes())
                + "    ·    " + date(file.lastModifiedTime(), "yyyy-MM-dd  HH:mm") + " 修改", "secondary");
        preview.getChildren().addAll(header, scroll);
        if (!hits.isEmpty()) preview.getChildren().add(footer);
        preview.getChildren().add(actions.toolbar(row));
    }

    private static HBox info(String title, String value) {
        var row = new HBox(24, label(title, "secondary"), new Label(value));
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static Label label(String value, String style) {
        var label = new Label(value);
        label.getStyleClass().add(style);
        return label;
    }

    private static String date(Instant instant, String pattern) {
        return DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault()).format(instant);
    }

    static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double value = bytes / 1024.0;
        String unit = "KB";
        if (value >= 1024) {
            value /= 1024;
            unit = "MB";
        }
        if (value >= 1024) {
            value /= 1024;
            unit = "GB";
        }
        return String.format(Locale.ROOT, "%.1f %s", value, unit);
    }

    @Override
    public void close() {
        icons.close();
    }
}
