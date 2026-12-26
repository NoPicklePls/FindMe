package org.findme.desktop;

import javafx.animation.AnimationTimer;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 固定按钮的感应区，只让玻璃圆片与名称跟随弹簧移动。 */
final class BubbleDock extends HBox {
    private record Entry(Button button, StackPane glass, Label caption) {}

    private final List<Entry> entries = new ArrayList<>();
    private final BubbleMotion motion = new BubbleMotion();
    private final Consumer<Region> frostBehind;
    private final AnimationTimer timer = new AnimationTimer() {
        private long previous;

        @Override
        public void handle(long now) {
            double seconds = previous == 0 ? 1.0 / 60 : (now - previous) / 1_000_000_000.0;
            boolean moving = motion.advance(seconds);
            render();
            previous = moving ? now : 0;
            if (!moving) stop();
        }
    };

    BubbleDock(Consumer<Region> frostBehind) {
        this.frostBehind = frostBehind;
        setAlignment(Pos.CENTER);
    }

    Region addEntry(String name, String path, Runnable action) {
        var glass = new StackPane(Icon.line(path, 23));
        glass.getStyleClass().add("bubble");
        glass.setMouseTransparent(true);
        frostBehind.accept(glass);
        var button = new Button("", glass);
        button.setAccessibleText(name);
        button.getStyleClass().add("entry");
        button.setOnAction(event -> action.run());
        var caption = new Label(name);
        caption.getStyleClass().add("entry-name");
        caption.setMouseTransparent(true);
        caption.setOpacity(0);

        int index = entries.size();
        entries.add(new Entry(button, glass, caption));
        getChildren().add(new StackPane(button, caption));
        button.hoverProperty().addListener((o, old, hovered) -> select(hovered ? index : -1));
        button.focusVisibleProperty().addListener((o, old, focused) -> select(focused ? index : -1));
        return glass;
    }

    private void select(int index) {
        // 键盘和鼠标都可以切换当前入口，但同一时刻只有一颗气泡放大。
        if (index < 0) {
            for (int i = 0; i < entries.size(); i++) {
                Button button = entries.get(i).button();
                if (button.isHover() || button.isFocusVisible()) index = i;
            }
        }
        motion.select(index);
        timer.start();
    }

    private void render() {
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            double lift = motion.lift(i);
            var glass = entry.glass();
            glass.setScaleX(1 + 0.26 * lift);
            glass.setScaleY(1 + 0.26 * lift);
            glass.setTranslateX(motion.offset(i));
            glass.setTranslateY(-7 * lift);
            entry.caption().setTranslateX(motion.offset(i));
            entry.caption().setTranslateY(53 - 5 * lift);
            entry.caption().setOpacity(Math.clamp((lift - 0.25) / 0.75, 0, 1));
        }
    }
}
