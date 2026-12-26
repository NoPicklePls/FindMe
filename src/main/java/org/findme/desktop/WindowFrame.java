package org.findme.desktop;

import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

/** 透明窗口没有系统标题栏。两个页面共用窗口按钮、移动和边缘缩放逻辑。 */
final class WindowFrame extends StackPane {
    private static final Cursor[][] CURSORS = {
            {Cursor.NW_RESIZE, Cursor.N_RESIZE, Cursor.NE_RESIZE},
            {Cursor.W_RESIZE, null, Cursor.E_RESIZE},
            {Cursor.SW_RESIZE, Cursor.S_RESIZE, Cursor.SE_RESIZE}
    };
    private final Stage stage;
    private Rectangle2D start;
    private double mouseX, mouseY;
    private int horizontal, vertical;

    WindowFrame(Stage stage) {
        this.stage = stage;
        var clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        clip.setArcWidth(36);
        clip.arcHeightProperty().bind(clip.arcWidthProperty());
        stage.maximizedProperty().addListener((o, old, full) -> clip.setArcWidth(full ? 0 : 36));
        setClip(clip);

        addEventFilter(MouseEvent.MOUSE_MOVED, e -> {
            locateEdges(e);
            setCursor(CURSORS[vertical + 1][horizontal + 1]);
        });
        addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            locateEdges(e);
            if (horizontal != 0 || vertical != 0) beginDrag(e);
        });
        addEventFilter(MouseEvent.MOUSE_DRAGGED, this::drag);
        addEventFilter(MouseEvent.MOUSE_RELEASED, e -> {
            if (e.getButton() == MouseButton.PRIMARY) start = null;
        });
    }

    StackPane header(Node left, Region center) {
        var minimize = Icon.button("最小化", "M5 12H19");
        var maximize = Icon.button("最大化", "M5 5H19V19H5Z");
        var restore = Icon.button("还原窗口", "M5 8H16V19H5ZM8 8V5H19V16H16");
        var close = Icon.button("关闭", "M5 5L19 19M19 5L5 19");
        minimize.setOnAction(e -> stage.setIconified(true));
        maximize.setOnAction(e -> stage.setMaximized(true));
        restore.setOnAction(e -> stage.setMaximized(false));
        // 自绘关闭按钮与系统 Alt+F4 共用同一个关闭请求。
        close.setOnAction(e -> stage.fireEvent(new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST)));
        close.getStyleClass().add("window-close");
        maximize.visibleProperty().bind(stage.maximizedProperty().not());
        restore.visibleProperty().bind(stage.maximizedProperty());
        var controls = new HBox(6, minimize, maximize, restore, close);
        controls.getChildren().forEach(button -> {
            button.getStyleClass().add("window-button");
            button.managedProperty().bind(button.visibleProperty());
        });
        controls.setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);

        var bar = new StackPane(left, controls);
        bar.getStyleClass().add("window-bar");
        bar.setMaxHeight(USE_PREF_SIZE);
        if (center != null) bar.getChildren().add(center);
        if (left instanceof Label) left.setMouseTransparent(true);
        StackPane.setAlignment(left, Pos.CENTER_LEFT);
        StackPane.setAlignment(controls, Pos.CENTER_RIGHT);
        bar.setOnMousePressed(e -> {
            if (e.getButton() != MouseButton.PRIMARY || e.getTarget() != bar) return;
            if (e.getClickCount() == 2) stage.setMaximized(!stage.isMaximized());
            else if (!stage.isMaximized()) beginDrag(e);
        });
        return bar;
    }

    // 圆角处加宽拖动区域。左、上为 -1，中间为 0，右、下为 1。
    private void locateEdges(MouseEvent e) {
        horizontal = vertical = 0;
        if (stage.isMaximized() || !stage.isResizable()) return;
        double x = e.getSceneX(), y = e.getSceneY();
        double dx = Math.min(x, getWidth() - x), dy = Math.min(y, getHeight() - y);
        int margin = dx < 15 && dy < 15 ? 15 : 6;
        if (dx < margin) horizontal = x < margin ? -1 : 1;
        if (dy < margin) vertical = y < margin ? -1 : 1;
    }

    private void beginDrag(MouseEvent e) {
        start = new Rectangle2D(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
        mouseX = e.getScreenX();
        mouseY = e.getScreenY();
        e.consume();
    }

    private void drag(MouseEvent e) {
        if (start == null || !e.isPrimaryButtonDown()) return;
        double dx = e.getScreenX() - mouseX;
        double dy = e.getScreenY() - mouseY;
        if (horizontal == 0 && vertical == 0) {
            stage.setX(start.getMinX() + dx);
            stage.setY(start.getMinY() + dy);
        }
        // 拖动左边或上边时，使用限制后的宽高反推坐标，让对边保持不动。
        if (horizontal != 0) {
            double width = Math.max(stage.getMinWidth(), start.getWidth() + horizontal * dx);
            stage.setWidth(width);
            if (horizontal < 0) stage.setX(start.getMaxX() - width);
        }
        if (vertical != 0) {
            double height = Math.max(stage.getMinHeight(), start.getHeight() + vertical * dy);
            stage.setHeight(height);
            if (vertical < 0) stage.setY(start.getMaxY() - height);
        }
        e.consume();
    }
}
