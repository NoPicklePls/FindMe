package org.findme.desktop;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.findme.desktop.LibrarySearch.Result;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** 左边每个文件一行，右边只展示检索服务返回的属性与段落。 */
final class SearchResults extends HBox {
    private final ListView<Result> files = new ListView<>();
    private final Label count = label("0", "count");
    private final Button library = new Button("我的文件库", Icon.line(Icon.FOLDER, 17));
    private final Button order = new Button("最新修改", Icon.line(Icon.DOWN, 15));
    private final VBox list = new VBox();
    private final VBox preview = new VBox(14);
    private final Button expand = Icon.button("放大详情", "M4 10V4h6m4 0h6v6M4 14v6h6m4 0h6v-6");
    private boolean newestFirst = true;

    SearchResults() {
        getStyleClass().add("results");
        var headline = new HBox(9, label("搜索结果", "heading"), count);
        headline.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(headline, Priority.ALWAYS);
        order.getStyleClass().add("sort");
        order.setOnAction(event -> {
            newestFirst = !newestFirst;
            order.setText(newestFirst ? "最新修改" : "最早修改");
            order.setGraphic(Icon.line(newestFirst ? Icon.DOWN : Icon.UP, 15));
            var selected = files.getSelectionModel().getSelectedItem();
            var rows = List.copyOf(files.getItems());
            files.getItems().setAll(rows.reversed());
            files.getSelectionModel().select(selected);
            if (selected != null) files.scrollTo(selected);
        });
        var tools = new HBox(headline, order);
        tools.setAlignment(Pos.CENTER_LEFT);
        tools.getStyleClass().add("list-title");
        files.setCellFactory(view -> new FileRow());
        files.getSelectionModel().selectedItemProperty().addListener((o, old, row) -> details(row));
        VBox.setVgrow(files, Priority.ALWAYS);
        library.getStyleClass().add("library-link");
        library.setAccessibleText("管理文件来源");
        library.setId("manage-sources");
        list.getChildren().addAll(tools, files, library);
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

    Button libraryButton() {
        return library;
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

    void message(String text) {
        files.setPlaceholder(label(text, "secondary"));
        files.getItems().clear();
        count.setText("0");
        order.setDisable(true);
        collapse();
        details(null);
    }

    void show(List<Result> rows) {
        files.setPlaceholder(label("没有匹配的文件", "secondary"));
        var ordered = newestFirst ? rows : rows.reversed();
        var selected = files.getSelectionModel().getSelectedItem();
        // 后台同步时不要把用户正在看的文档切回第一项。
        if (selected != null && files.getItems().equals(ordered)) return;
        files.getItems().setAll(ordered);
        count.setText(Integer.toString(rows.size()));
        order.setDisable(rows.size() < 2);
        if (rows.isEmpty()) {
            collapse();
            preview.getChildren().setAll(label("试试其他关键词或调整筛选条件", "secondary"));
        } else {
            var current = selected == null ? null : ordered.stream()
                    .filter(r -> r.file().path().equals(selected.file().path())).findFirst().orElse(null);
            files.getSelectionModel().select(current == null ? ordered.getFirst() : current);
            if (current == null) files.scrollTo(0);
        }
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

    private static String size(long bytes) {
        return bytes < 1024 ? bytes + " B" : String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
    }

    private static final class FileRow extends ListCell<Result> {
        @Override
        protected void updateItem(Result row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) {
                setGraphic(null);
                setAccessibleText(null);
                return;
            }
            var file = row.file();
            String extension = file.extension().toUpperCase(Locale.ROOT);
            var icon = label(extension.isBlank() ? "FILE" : extension, "file-icon");
            icon.setMaxWidth(36);
            if (extension.equals("PDF") || extension.equals("DOCX")) icon.getStyleClass().add(file.extension());
            var path = label(row.folder(), "secondary");
            path.setTooltip(new Tooltip(file.path().getParent().toString()));
            path.setGraphic(Icon.line(Icon.FOLDER, 14));
            var name = new VBox(5, label(file.fileName(), "file-title"), path);
            name.setMinWidth(0);
            HBox.setHgrow(name, Priority.ALWAYS);
            var modified = file.lastModifiedTime();
            boolean today = modified.atZone(ZoneId.systemDefault()).toLocalDate().equals(LocalDate.now());
            var time = label(date(modified, today ? "HH:mm" : "MM-dd"), "secondary");
            time.setMinWidth(USE_PREF_SIZE);
            var line = new HBox(12, icon, name, time);
            line.setAlignment(Pos.CENTER_LEFT);
            line.prefWidthProperty().bind(widthProperty().subtract(26));
            setAccessibleText(file.fileName() + "，" + row.folder());
            setGraphic(line);
        }
    }
}
