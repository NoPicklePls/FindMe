package org.findme.desktop;

import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.findme.model.FileMetadata;
import org.findme.service.FileActions;
import org.findme.service.LibrarySearch;

import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;

/** 三种整理结果共用一份虚拟列表。每一行始终绑定原来选中的路径。 */
final class OrganizedFiles extends VBox {
    record Row(FileMetadata file, String badge, String failure) {
        Row(FileMetadata file, String badge) {
            this(file, badge, "");
        }
    }

    private final ListView<Row> list = new ListView<>();
    private final HBox footer = new HBox(12);
    private final ResultActions actions;
    private Consumer<FileMetadata> extra;
    private String extraTitle;
    private Path sampleRoot;

    OrganizedFiles(ResultActions actions) {
        super(10);
        this.actions = actions;
        setMinHeight(0);
        list.setId("organized-files");
        list.setAccessibleText("整理结果");
        list.setMinHeight(0);
        list.setFixedCellSize(66);
        list.setCellFactory(view -> new FileRow());
        list.getSelectionModel().selectedItemProperty().addListener((o, old, row) -> toolbar(row));
        list.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                open(list.getSelectionModel().getSelectedItem());
                e.consume();
            }
        });
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("organize-footer");
        footer.managedProperty().bind(footer.visibleProperty());
        getChildren().addAll(list, footer);
        VBox.setVgrow(list, Priority.ALWAYS);
    }

    void setSampleRoot(Path sampleRoot) {
        this.sampleRoot = sampleRoot;
    }

    void show(List<Row> rows, String empty, String title, Consumer<FileMetadata> action) {
        extra = action;
        extraTitle = title;
        var placeholder = new Label(empty);
        placeholder.getStyleClass().add("source-muted");
        placeholder.setWrapText(true);
        list.setPlaceholder(placeholder);
        list.getSelectionModel().clearSelection();
        list.setItems(FXCollections.observableList(rows));
        if (!rows.isEmpty()) {
            list.getSelectionModel().selectFirst();
            list.scrollTo(0);
        }
        if (rows.isEmpty()) toolbar(null);
    }

    private void toolbar(Row row) {
        footer.getChildren().clear();
        footer.setVisible(row != null && row.failure().isEmpty());
        if (!footer.isVisible()) return;
        var buttons = actions.toolbar(result(row));
        HBox.setHgrow(buttons, Priority.ALWAYS);
        var action = new Button(extraTitle);
        action.getStyleClass().add("source-link");
        action.setOnAction(e -> extra.accept(row.file()));
        footer.getChildren().addAll(buttons, action);
    }

    private LibrarySearch.Result result(Row row) {
        return new LibrarySearch.Result(row.file(), row.file().path().getParent().toString(), List.of());
    }

    private void open(Row row) {
        if (row != null && row.failure().isEmpty()) actions.execute(result(row), FileActions.Action.OPEN);
    }

    private final class FileRow extends ListCell<Row> {
        private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd  HH:mm")
                .withZone(ZoneId.systemDefault());
        private final Label badge = new Label();
        private final Label name = new Label();
        private final Label folder = new Label();
        private final Label size = new Label();
        private final Label date = new Label();
        private final Tooltip tip = new Tooltip();
        private final HBox line;

        FileRow() {
            badge.getStyleClass().add("organize-badge");
            name.getStyleClass().add("source-name");
            folder.getStyleClass().add("source-muted");
            folder.setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
            size.getStyleClass().add("source-muted");
            date.getStyleClass().add("source-muted");
            var title = new VBox(4, name, folder);
            title.setMinWidth(0);
            HBox.setHgrow(title, Priority.ALWAYS);
            var detail = new VBox(4, date, size);
            detail.setAlignment(Pos.CENTER_RIGHT);
            detail.setMinWidth(USE_PREF_SIZE);
            line = new HBox(15, badge, title, detail);
            line.setAlignment(Pos.CENTER_LEFT);
            line.prefWidthProperty().bind(widthProperty().subtract(30));
            setOnMouseClicked(e -> {
                if (e.getClickCount() == 2 && e.getButton() == MouseButton.PRIMARY) open(getItem());
            });
        }

        @Override
        protected void updateItem(Row row, boolean empty) {
            super.updateItem(row, empty);
            if (empty || row == null) {
                setGraphic(null);
                setTooltip(null);
                setAccessibleText(null);
                return;
            }
            var file = row.file();
            badge.setText(row.badge());
            name.setText(file.fileName());
            Path parent = file.path().getParent();
            if (sampleRoot != null && parent.startsWith(sampleRoot)) parent = sampleRoot.relativize(parent);
            folder.setText(row.failure().isEmpty() ? parent.toString().replace('\\', '/') : row.failure());
            date.setText(TIME.format(file.lastModifiedTime()));
            size.setText(SearchResults.size(file.sizeBytes()));
            tip.setText(file.path() + (row.failure().isEmpty() ? "" : "\n" + row.failure()));
            setAccessibleText(row.badge() + " " + tip.getText());
            setTooltip(tip);
            setGraphic(line);
        }
    }
}
