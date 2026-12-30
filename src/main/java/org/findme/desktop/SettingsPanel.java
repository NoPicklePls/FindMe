package org.findme.desktop;

import javafx.animation.*;
import javafx.beans.binding.Bindings;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;
import org.findme.service.CloudSession;

import java.io.IOException;
import java.util.function.Consumer;

/** 首页的统一设置面板。子页共用返回、关闭和键盘逻辑。 */
final class SettingsPanel extends StackPane implements AutoCloseable {
    private static final Interpolator EASE = Interpolator.SPLINE(.23, .82, .25, 1);
    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");
    private final HomePage home;
    private final CloseBehavior tray;
    private final AiSettings ai;
    private final HBox card = new HBox();
    private final VBox sidebar = new VBox(6);
    private final Label heading = label("", "settings-title");
    private final ScrollPane scroll = new ScrollPane();
    private final Button back = Icon.button("返回 AI 助手", "M15 5l-7 7 7 7");
    private final GaussianBlur blur = new GaussianBlur(0);
    private final Timeline reveal = new Timeline();
    private boolean closing;
    private int tab;

    SettingsPanel(HomePage home, CloudSession cloud, CloseBehavior tray) {
        this.home = home;
        this.tray = tray;
        ai = new AiSettings(this, cloud);
        getStyleClass().add("settings-overlay");
        setVisible(false);
        managedProperty().bind(visibleProperty());
        card.getStyleClass().add("settings-panel");
        card.setMaxSize(736, 496);
        card.setMinSize(0, 0);
        sidebar.getStyleClass().add("settings-sidebar");
        sidebar.getChildren().add(label("设置", "settings-brand"));
        nav("外观", Icon.IMAGE, "appearance");
        nav("AI 助手", Icon.MESSAGE, "assistant");
        nav("通用", Icon.FILTER, "general");
        var space = new Region();
        VBox.setVgrow(space, Priority.ALWAYS);
        sidebar.getChildren().addAll(space, label("FindMe   " + System.getProperty("jpackage.app-version", "0.1.1"), "settings-version"));
        var close = Icon.button("关闭设置", "M6 6l12 12M6 18 18 6");
        close.getStyleClass().add("settings-close");
        close.setOnAction(e -> dismiss());
        back.setOnAction(e -> select(1));
        back.managedProperty().bind(back.visibleProperty());
        back.getStyleClass().add("settings-back");
        HBox.setHgrow(heading, Priority.ALWAYS);
        heading.setMaxWidth(Double.MAX_VALUE);
        var header = new HBox(8, back, heading, close);
        header.setAlignment(Pos.CENTER_LEFT);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setFocusTraversable(false);
        scroll.setMinSize(0, 0);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        var main = new VBox(20, header, scroll);
        main.setMinWidth(0);
        main.getStyleClass().add("settings-main");
        HBox.setHgrow(main, Priority.ALWAYS);
        card.getChildren().addAll(sidebar, main);
        getChildren().add(card);
        setOnMouseClicked(e -> { if (e.getTarget() == this) dismiss(); });
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                if (back.isVisible()) select(1);
                else dismiss();
                e.consume();
            }
        });
    }

    private void nav(String title, String icon, String id) {
        int index = sidebar.getChildren().size() - 1;
        var item = new Button(title, Icon.line(icon, 19));
        item.setId("settings-" + id);
        item.getStyleClass().add("settings-nav");
        item.setMaxWidth(Double.MAX_VALUE);
        item.setOnAction(e -> select(index));
        sidebar.getChildren().add(item);
    }

    void open() {
        if (isVisible()) return;
        closing = false;
        card.setDisable(false);
        setVisible(true);
        select(tab);
        applyCss();
        layout();
        home.setEffect(blur);
        var origin = home.settings.localToScene(home.settings.getLayoutBounds());
        var bounds = sceneToLocal(origin);
        double dx = bounds.getCenterX() - getWidth() / 2;
        double dy = bounds.getCenterY() - getHeight() / 2;
        reveal.getKeyFrames().setAll(frame(0, dx, dy, .08, 0, 0), frame(340, 0, 0, 1, 1, 9));
        reveal.setOnFinished(null);
        reveal.setRate(1);
        reveal.playFromStart();
        sidebar.getChildren().get(tab + 1).requestFocus();
    }

    private KeyFrame frame(int ms, double x, double y, double scale, double fade, double radius) {
        return new KeyFrame(Duration.millis(ms),
                new KeyValue(card.translateXProperty(), x, EASE), new KeyValue(card.translateYProperty(), y, EASE),
                new KeyValue(card.scaleXProperty(), scale, EASE), new KeyValue(card.scaleYProperty(), scale, EASE),
                new KeyValue(opacityProperty(), fade, EASE), new KeyValue(blur.radiusProperty(), radius, EASE));
    }

    private void dismiss() {
        if (closing) return;
        closing = true;
        ai.cancel();
        card.setDisable(true);
        reveal.setOnFinished(e -> {
            home.setEffect(null);
            setVisible(false);
            scroll.setContent(null);
            home.focusInput();
        });
        reveal.setRate(-1.55);
        reveal.play();
    }

    private void select(int index) {
        ai.cancel();
        tab = index;
        for (int i = 0; i < 3; i++) sidebar.getChildren().get(i + 1).pseudoClassStateChanged(ACTIVE, tab == i);
        switch (tab) {
            case 0 -> page("外观", false, appearance());
            case 1 -> ai.main();
            case 2 -> page("通用", false, general());
        }
    }

    void page(String title, boolean child, Node... items) {
        heading.setText(title);
        back.setVisible(child);
        var body = new VBox(14, items);
        body.getStyleClass().add("settings-body");
        scroll.setContent(body);
        scroll.setVvalue(0);
        var slide = new TranslateTransition(Duration.millis(210), body);
        slide.setFromX(child ? 16 : -7);
        slide.setToX(0);
        slide.setInterpolator(EASE);
        var fade = new FadeTransition(Duration.millis(180), body);
        fade.setFromValue(.1);
        fade.setToValue(1);
        new ParallelTransition(slide, fade).play();
        if (child) back.requestFocus();
        else sidebar.getChildren().get(tab + 1).requestFocus();
    }

    private VBox appearance() {
        var wall = home.background;
        var preview = new StackPane();
        round(preview, 16);
        preview.setId("wallpaper-preview");
        preview.setPrefHeight(218);
        preview.setMinHeight(170);
        var photo = new Region();
        photo.backgroundProperty().bind(wall.image.map(SettingsPanel::cover));
        photo.backgroundProperty().addListener((o, old, value) -> {
            if (old == null || !preview.isVisible()) return;
            var previous = new Region();
            previous.setBackground(old);
            preview.getChildren().add(1, previous);
            var dissolve = new FadeTransition(Duration.millis(280), previous);
            dissolve.setToValue(0);
            dissolve.setOnFinished(e -> preview.getChildren().remove(previous));
            dissolve.play();
        });
        preview.getChildren().add(photo);
        var title = label("", "wallpaper-name");
        title.textProperty().bind(Bindings.createStringBinding(
                () -> wall.busy.get() ? "正在载入…" : wall.choice.title, wall.image, wall.busy));
        StackPane.setAlignment(title, Pos.BOTTOM_LEFT);
        StackPane.setMargin(title, new javafx.geometry.Insets(14));
        preview.getChildren().add(title);
        var reset = action("恢复默认", () -> wall.select(Wallpaper.Choice.LAKE));
        reset.disableProperty().bind(wall.busy.or(wall.image.isEqualTo(wall.lake)));
        var local = new Button("本地图片", Icon.line("M12 5v14M5 12h14", 21));
        local.setId("wallpaper-local");
        local.getStyleClass().add("local-image");
        local.setOnAction(e -> wall.choose(getScene().getWindow()));
        var choices = new HBox(12, preset(wall, Wallpaper.Choice.LAKE, wall.lake),
                preset(wall, Wallpaper.Choice.HILLS, wall.hills), local);
        for (var node : choices.getChildren()) {
            HBox.setHgrow(node, Priority.ALWAYS);
            var button = (Button)node;
            button.setMaxWidth(Double.MAX_VALUE);
            button.setPrefSize(140, 76);
        }
        choices.disableProperty().bind(wall.busy);
        var warning = label("", "settings-warning");
        warning.textProperty().bind(wall.warning);
        warning.managedProperty().bind(warning.textProperty().isNotEmpty());
        var caption = label("首页背景", "settings-caption");
        caption.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(caption, Priority.ALWAYS);
        var bar = new HBox(caption, reset);
        bar.setAlignment(Pos.CENTER_LEFT);
        return new VBox(12, preview, bar, choices, warning);
    }

    private Button preset(Wallpaper wall, Wallpaper.Choice choice, Image image) {
        var thumbnail = new Region();
        round(thumbnail, 9);
        thumbnail.setBackground(cover(image));
        thumbnail.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        var item = new Button("", thumbnail);
        item.setAccessibleText(choice.title);
        item.setTooltip(new Tooltip(choice.title));
        item.getStyleClass().add("wallpaper-item");
        item.setId("wallpaper-" + choice.name().toLowerCase(java.util.Locale.ROOT));
        item.setOnAction(e -> wall.select(choice));
        item.styleProperty().bind(wall.image.map(img -> img == image ? "-fx-border-color: #3275dd;" : ""));
        return item;
    }

    private static void round(Region region, double radius) {
        var clip = new Rectangle();
        clip.widthProperty().bind(region.widthProperty());
        clip.heightProperty().bind(region.heightProperty());
        clip.setArcWidth(radius * 2);
        clip.setArcHeight(radius * 2);
        region.setClip(clip);
    }

    private static Background cover(Image image) {
        var size = new BackgroundSize(-1, -1, false, false, false, true);
        return new Background(new BackgroundImage(image, BackgroundRepeat.NO_REPEAT,
                BackgroundRepeat.NO_REPEAT, BackgroundPosition.CENTER, size));
    }

    private VBox general() {
        var note = label("", "settings-warning");
        var toggle = toggle("keep-running", "关闭后留在系统托盘", tray.keepRunning(), null);
        toggle.setDisable(!tray.available());
        toggle.setOnAction(e -> {
            try {
                tray.setKeepRunning(toggle.isSelected());
                note.setText("");
            } catch (IOException ex) {
                toggle.setSelected(tray.keepRunning());
                note.setText("无法保存关闭偏好，请检查数据目录。");
            }
        });
        return new VBox(12, group(row("关闭后留在系统托盘",
                tray.available() ? "双击托盘图标重新打开 FindMe" : "当前系统不支持托盘", toggle)), note);
    }

    static VBox group(Node... rows) {
        var box = new VBox();
        box.getStyleClass().add("settings-group");
        for (Node r : rows) {
            if (!box.getChildren().isEmpty()) {
                var rule = new Region();
                rule.getStyleClass().add("settings-rule");
                box.getChildren().add(rule);
            }
            box.getChildren().add(r);
        }
        return box;
    }

    static HBox row(String title, String subtitle, Node... controls) {
        return line(title, subtitle == null ? null : label(subtitle, "settings-hint"), controls);
    }

    static HBox line(String title, Label subtitle, Node... controls) {
        var labels = new VBox(3, label(title, "settings-caption"));
        if (subtitle != null) labels.getChildren().add(subtitle);
        labels.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(labels, Priority.ALWAYS);
        var line = new HBox(10, labels);
        line.setAlignment(Pos.CENTER_LEFT);
        line.getChildren().addAll(controls);
        line.getStyleClass().add("settings-row");
        return line;
    }

    static Label label(String text, String style) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        label.getStyleClass().add(style);
        return label;
    }

    static Button action(String text, Runnable handler) {
        var button = new Button(text);
        button.setMinWidth(USE_PREF_SIZE);
        button.getStyleClass().add("settings-action");
        button.setOnAction(e -> handler.run());
        return button;
    }

    static ToggleButton toggle(String id, String name, boolean on, Consumer<Boolean> change) {
        var knob = new Region();
        knob.getStyleClass().add("switch-knob");
        knob.setTranslateX(on ? 8 : -8);
        var button = new ToggleButton("", knob);
        button.setId(id);
        button.setAccessibleText(name);
        button.getStyleClass().add("settings-switch");
        button.setSelected(on);
        var slide = new TranslateTransition(Duration.millis(165), knob);
        slide.setInterpolator(EASE);
        button.selectedProperty().addListener((o, before, checked) -> {
            slide.stop();
            slide.setToX(checked ? 8 : -8);
            slide.playFromStart();
        });
        if (change != null) button.setOnAction(e -> change.accept(button.isSelected()));
        return button;
    }

    @Override public void close() {
        reveal.stop();
        ai.cancel();
    }
}
