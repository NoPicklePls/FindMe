package org.findme.desktop;

import javafx.scene.Group;
import javafx.scene.control.Button;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;

/** 用统一的 24 × 24 坐标绘制线条图标，按钮名称也供键盘和屏幕阅读器使用。 */
final class Icon {
    static final String SEARCH = "M17 17l4.4 4.4 M19 10.8a8.2 8.2 0 1 1-16.4 0 8.2 8.2 0 1 1 16.4 0";
    static final String RESTORE = "M3.5 4.6v5h5 M3.8 9A8.7 8.7 0 1 1 4 15.5M12 7v5.2l3.5 2.1";
    static final String CREATE = "M4.8 7H7l1.7-3h6.6L17 7h2.2A2.8 2.8 0 0 1 22 9.8v7.4A2.8 2.8 0 0 1 19.2 20H4.8A2.8 2.8 0 0 1 2 17.2V9.8A2.8 2.8 0 0 1 4.8 7ZM12 10v6.5M8.75 13.25h6.5";
    static final String FOLDER = "M2.5 7A2.5 2.5 0 0 1 5 4.5h4l3 3h7a2.5 2.5 0 0 1 2.5 2.5v7.5A2.5 2.5 0 0 1 19 20H5a2.5 2.5 0 0 1-2.5-2.5ZM3 11h18";
    static final String IMAGE = "M7 4h10q4 0 4 4v8q0 4-4 4H7q-4 0-4-4V8q0-4 4-4ZM4 17l5-5 3 3 5-5 4 4M10 8.6a1.4 1.4 0 1 1-2.8 0 1.4 1.4 0 1 1 2.8 0";
    static final String FILTER = "M3 7h4m5 0h9M3 17h10m5 0h3M12 7a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0M18 17a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0";
    static final String UP = "M12 20V4m-7 7 7-7 7 7";
    static final String DOWN = "M12 4v16m-7-7 7 7 7-7";
    static final String MESSAGE = "M8 3.5h8a5.5 5.5 0 0 1 5.5 5.5v4a5.5 5.5 0 0 1-5.5 5.5h-5L5 21v-3.4A5.5 5.5 0 0 1 2.5 13V9A5.5 5.5 0 0 1 8 3.5ZM8 9h8M8 13h5";

    static final String GEAR = "M9.5 4l.6-2h3.8l.6 2 2.2 1.2 2.2-.4 2 3.4-1.5 1.7v4.2l1.5 1.7-2 3.4-2.2-.4-2.2 1.2-.6 2h-3.8l-.6-2-2.2-1.2-2.2.4-2-3.4 1.5-1.7V9.9L3.1 8.2l2-3.4 2.2.4ZM15.5 12a3.5 3.5 0 1 1-7 0 3.5 3.5 0 1 1 7 0";

    private Icon() {
    }

    static Group line(String path, double size) {
        var shape = new SVGPath();
        shape.setContent(path);
        shape.getStyleClass().add("glyph");
        return sized(shape, size);
    }

    private static Group sized(SVGPath shape, double size) {
        var bounds = new Rectangle(24, 24, Color.TRANSPARENT);
        var icon = new Group(bounds, shape);
        icon.setScaleX(size / 24);
        icon.setScaleY(size / 24);
        return new Group(icon);
    }

    static Button button(String name, String path) {
        var button = new Button("", line(path, 18));
        button.setAccessibleText(name);
        return button;
    }
}
