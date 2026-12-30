package org.findme.desktop;

import javafx.collections.FXCollections;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.findme.service.WorkspaceData;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.Tag;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.function.Consumer;

/** 清单和任务分栏共用文件关联。拖动仅在本窗口内传递选项，不向系统传递文件。 */
final class WorkspaceFiles implements AutoCloseable {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd  HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final PseudoClass DROP = PseudoClass.getPseudoClass("drop");
    private final FileTypeIcons icons = new FileTypeIcons();
    private final Consumer<Item> edit;
    private final WorkspacePage page;
    private Item dragging;

    void icon(String extension, Consumer<javafx.scene.image.Image> target) {
        icons.request(extension, target);
    }

    WorkspaceFiles(WorkspacePage page, Consumer<Item> edit) {
        this.page = page;
        this.edit = edit;
    }

    void target(Node node, long categoryId, Tag tag) {
        node.setOnDragOver(event -> {
            if (canDrop()) {
                event.acceptTransferModes(TransferMode.COPY);
                node.pseudoClassStateChanged(DROP, true);
                event.consume();
            }
        });
        node.setOnDragExited(event -> node.pseudoClassStateChanged(DROP, false));
        node.setOnDragDropped(event -> {
            node.pseudoClassStateChanged(DROP, false);
            var item = dragging;
            if (!canDrop()) return;
            var tags = new HashSet<>(item.tags());
            if (tag != null) tags.add(tag.id());
            page.saveFile(item, tag == null ? categoryId : item.categoryId(), tags);
            event.setDropCompleted(true);
            event.consume();
        });
    }

    private boolean canDrop() {
        return dragging != null && page.data != null && page.data.active() != null
                && dragging.workspaceId() == page.data.active().id();
    }

    Node board(List<Item> rows) {
        var lanes = new HBox(12);
        var tags = page.data.view().tags().stream().filter(t -> !t.content()).toList();
        for (var tag : tags) {
            var lane = column((tag.global() ? "全局 · " : "") + tag.name(),
                    rows.stream().filter(item -> item.tags().contains(tag.id())).toList());
            target(lane, -1, tag);
            lanes.getChildren().add(lane);
        }
        var bare = rows.stream().filter(item -> tags.stream().noneMatch(t -> item.tags().contains(t.id()))).toList();
        if (!bare.isEmpty() || tags.isEmpty()) lanes.getChildren().add(column("无任务标签", bare));
        var scroll = new ScrollPane(lanes);
        scroll.setFitToHeight(true);
        scroll.setFitToWidth(true);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return scroll;
    }

    private VBox column(String name, List<Item> rows) {
        var heading = new Label(name + "   ·   " + rows.size());
        heading.setTooltip(new Tooltip(name));
        heading.getStyleClass().add("source-name");
        var list = list(rows, true, false);
        VBox.setVgrow(list, Priority.ALWAYS);
        var lane = new VBox(12, heading, list);
        lane.getStyleClass().add("ws-lane");
        lane.setMinWidth(194);
        lane.setPrefWidth(245);
        lane.setMaxWidth(385);
        HBox.setHgrow(lane, Priority.ALWAYS);
        return lane;
    }

    ListView<Item> list(List<Item> rows, boolean compact, boolean global) {
        var list = new ListView<>(FXCollections.observableList(rows));
        list.getStyleClass().add("ws-files");
        list.setFixedCellSize(compact ? 86 : 72);
        list.setMinSize(0, 0);
        list.setPlaceholder(new Label(compact ? "暂无文件" : "这里还没有匹配的文件"));
        list.setCellFactory(v -> new FileCell(compact, global, page.data));
        list.setOnKeyPressed(e -> {
            var item = list.getSelectionModel().getSelectedItem();
            if (item != null && e.getCode() == KeyCode.ENTER) {
                edit.accept(item);
                e.consume();
            }
        });
        return list;
    }

    private final class FileCell extends ListCell<Item> {
        private final ImageView image = new ImageView();
        private final Label title = new Label(), subtitle = new Label(), date = new Label(), marks = new Label();
        private final HBox row;
        private final boolean global;
        private final WorkspaceData data;

        FileCell(boolean compact, boolean global, WorkspaceData data) {
            this.global = global;
            this.data = data;
            image.setFitHeight(compact ? 24 : 30);
            image.setFitWidth(compact ? 24 : 30);
            image.setPreserveRatio(true);
            title.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            title.getStyleClass().add("source-name");
            subtitle.getStyleClass().add("source-muted");
            date.getStyleClass().add("source-muted");
            marks.getStyleClass().add("ws-chip");
            var names = new VBox(5, title, subtitle);
            names.setMinWidth(0);
            HBox.setHgrow(names, Priority.ALWAYS);
            row = new HBox(compact ? 6 : 11, image, names);
            if (!compact) {
                var star = Icon.button("标为重点", WorkspaceOverview.STAR);
                star.getStyleClass().add("ws-star");
                star.setOnAction(e -> { if (getItem() != null) page.star(getItem()); });
                itemProperty().addListener((o, old, item) -> {
                    if (item == null) return;
                    star.pseudoClassStateChanged(PseudoClass.getPseudoClass("active"), item.starred());
                    star.setAccessibleText(item.starred() ? "取消重点" : "标为重点");
                    star.setTooltip(new Tooltip(star.getAccessibleText()));
                });
                row.getChildren().addAll(marks, date, star);
                marks.maxWidthProperty().bind(widthProperty().multiply(.33));
                date.setMinWidth(USE_PREF_SIZE);
            }
            row.setAlignment(Pos.CENTER_LEFT);
            row.prefWidthProperty().bind(widthProperty().subtract(compact ? 18 : 28));
            setOnMouseClicked(e -> {
                for (Node n = e.getPickResult().getIntersectedNode(); n != null && n != this; n = n.getParent()) {
                    if (n instanceof javafx.scene.control.Button) return;
                }
                if (getItem() != null && e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()) {
                    edit.accept(getItem());
                }
            });
            setOnDragDetected(e -> {
                if (getItem() == null || global) return;
                dragging = getItem();
                var board = startDragAndDrop(TransferMode.COPY);
                var content = new ClipboardContent();
                content.putString("FindMe");
                board.setContent(content);
                e.consume();
            });
            setOnDragDone(e -> dragging = null);
        }

        @Override protected void updateItem(Item item, boolean empty) {
            super.updateItem(item, empty);
            image.setImage(null);
            if (empty || item == null) {
                setGraphic(null);
                setTooltip(null);
                setAccessibleText(null);
                return;
            }
            var file = item.file();
            icons.request(file.extension(), icon -> {
                if (getItem() == item) image.setImage(icon);
            });
            title.setText(file.fileName());
            var location = data.location(item);
            if (global) {
                var space = data.spaces().stream().filter(s -> s.id() == item.workspaceId()).findFirst().orElseThrow();
                location = space.name() + "  ·  " + location;
            }
            subtitle.setText(location);
            date.setText(TIME.format(file.lastModifiedTime()));
            var labels = data.views().get(item.workspaceId()).tags().stream()
                    .filter(t -> item.tags().contains(t.id())).map(Tag::name).toList();
            marks.setText(String.join("  ·  ", labels));
            marks.setVisible(!labels.isEmpty());
            setTooltip(new Tooltip(file.path() + "\n" + location + (labels.isEmpty() ? "" : "  ·  " + marks.getText())));
            setAccessibleText(file.fileName() + " " + location + " " + marks.getText());
            setGraphic(row);
        }
    }

    @Override public void close() { icons.close(); }
}
