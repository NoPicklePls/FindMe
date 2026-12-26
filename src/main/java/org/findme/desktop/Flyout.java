package org.findme.desktop;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/** 面板叠放在当前页面，不挤占内容区域。点击外部或按 Esc 收起。 */
final class Flyout extends VBox {
    Flyout(StackPane page, Button trigger, Pos alignment) {
        getStyleClass().add("flyout");
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        setVisible(false);
        setAlignment(Pos.CENTER_LEFT);
        StackPane.setAlignment(this, alignment);
        page.getChildren().add(this);
        trigger.setOnAction(event -> setVisible(!isVisible()));
        page.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (!isVisible()) return;
            for (Node node = event.getPickResult().getIntersectedNode(); node != null; node = node.getParent()) {
                if (node == trigger || node == this) return;
            }
            setVisible(false);
        });
        page.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE && isVisible()) {
                setVisible(false);
                trigger.requestFocus();
                event.consume();
            }
        });
    }
}
