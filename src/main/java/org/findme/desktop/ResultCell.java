package org.findme.desktop;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.findme.desktop.FileActions.Action;
import org.findme.desktop.LibrarySearch.Result;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** ListView 会反复使用同一个单元格。滚动时只更换内容，异步图标必须与当前文件类型一致。 */
final class ResultCell extends ListCell<Result> {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM-dd");
    private final FileTypeIcons icons;
    private final ImageView image = new ImageView();
    private final Label fallback = new Label();
    private final Label title = new Label();
    private final Label folder = new Label();
    private final Label time = new Label();
    private final Tooltip path = new Tooltip();
    private final HBox line;

    ResultCell(FileTypeIcons icons, ResultActions actions) {
        this.icons = icons;
        image.setFitWidth(32);
        image.setFitHeight(32);
        image.setPreserveRatio(true);
        fallback.getStyleClass().add("file-icon");
        fallback.setMaxWidth(36);
        fallback.visibleProperty().bind(image.imageProperty().isNull());
        var type = new StackPane(fallback, image);
        type.setMinWidth(36);
        title.getStyleClass().add("file-title");
        folder.getStyleClass().add("secondary");
        folder.setGraphic(Icon.line(Icon.FOLDER, 14));
        time.getStyleClass().add("secondary");
        time.setMinWidth(USE_PREF_SIZE);
        var name = new VBox(5, title, folder);
        name.setMinWidth(0);
        name.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(name, Priority.ALWAYS);
        line = new HBox(12, type, name, time);
        line.setAlignment(Pos.CENTER_LEFT);
        line.prefWidthProperty().bind(widthProperty().subtract(26));
        setOnMouseClicked(event -> {
            if (!isEmpty() && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                actions.execute(getItem(), Action.OPEN);
                event.consume();
            }
        });
        setOnContextMenuRequested(event -> {
            if (isEmpty() || event.isKeyboardTrigger()) return;
            var row = getItem();
            getListView().requestFocus();
            getListView().getSelectionModel().select(getIndex());
            actions.menu(row, false).show(this, event.getScreenX(), event.getScreenY());
            event.consume();
        });
    }

    @Override
    protected void updateItem(Result row, boolean empty) {
        super.updateItem(row, empty);
        image.setImage(null);
        if (empty || row == null) {
            setGraphic(null);
            setAccessibleText(null);
            setTooltip(null);
            return;
        }
        var file = row.file();
        String extension = file.extension();
        fallback.setText(extension.isBlank() ? "FILE" : extension.toUpperCase(Locale.ROOT));
        icons.request(extension, icon -> {
            if (getItem() != null && getItem().file().extension().equals(extension)) image.setImage(icon);
        });
        title.setText(file.fileName());
        folder.setText(row.reason().isEmpty() ? row.folder() : row.reason());
        path.setText(file.path() + (row.reason().isEmpty() ? "" : "\n" + row.reason()));
        setTooltip(path);
        var modified = file.lastModifiedTime().atZone(ZoneId.systemDefault());
        time.setText(modified.format(modified.toLocalDate().equals(LocalDate.now()) ? TIME : DATE));
        setAccessibleText(file.fileName() + "，" + row.folder());
        setGraphic(line);
    }
}
