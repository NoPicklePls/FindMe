package org.findme.desktop;

import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.effect.BoxBlur;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Background;
import javafx.scene.layout.BackgroundImage;
import javafx.scene.layout.BackgroundPosition;
import javafx.scene.layout.BackgroundRepeat;
import javafx.scene.layout.BackgroundSize;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.stage.FileChooser;
import javafx.util.Duration;

import java.io.File;

/** 首页输入交给确认面板，普通的文件查找入口始终在本地运行。 */
final class HomePage extends StackPane {
    private final TextField prompt = new TextField();
    private final Label notice = new Label();
    private final PauseTransition dismiss = new PauseTransition(Duration.seconds(2.6));
    private final Region wallpaper = new Region();
    private final VBox center = new VBox(16);
    private final Region searchBubble;
    private final Region workspaceBubble;
    private boolean fromWorkspace;
    private final Group glassMask = new Group();
    private final Image lake = new Image(getClass().getResource("lake.jpg").toExternalForm());
    private final Image hills = new Image(getClass().getResource("hills.jpg").toExternalForm());
    private Image selected;
    private Image loading;

    HomePage(WindowFrame frame, Runnable openSearch, Runnable openWorkspace, CloudPanel cloud) {
        getStyleClass().add("home");
        // 共用一层模糊底图，只在输入框和气泡的轮廓内显示，文字和图标保持清晰。
        var blurred = new Region();
        blurred.backgroundProperty().bind(wallpaper.backgroundProperty());
        blurred.setEffect(new BoxBlur(22, 22, 3));
        blurred.setCache(true);
        var frost = new StackPane(blurred);
        frost.setClip(glassMask);
        frost.setMouseTransparent(true);
        var shade = new Region();
        shade.getStyleClass().add("shade");
        var logo = new Label("FindMe");
        logo.getStyleClass().add("brand");
        var header = frame.header(logo, null);
        header.opacityProperty().bind(center.opacityProperty());
        setAlignment(header, Pos.TOP_CENTER);

        var dock = new BubbleDock(this::frostBehind);
        dock.addEntry("复原快照", Icon.RESTORE, () -> message("复原快照尚未开放"));
        dock.addEntry("建立快照", Icon.CREATE, () -> message("建立快照尚未开放"));
        searchBubble = dock.addEntry("文件查找", Icon.SEARCH, () -> {
            fromWorkspace = false;
            notice.setVisible(false);
            openSearch.run();
        });
        workspaceBubble = dock.addEntry("文件管理", Icon.FOLDER, () -> {
            fromWorkspace = true;
            notice.setVisible(false);
            openWorkspace.run();
        });
        center.getChildren().addAll(taskBar(cloud), dock);
        frost.opacityProperty().bind(center.opacityProperty());
        center.setMaxHeight(USE_PREF_SIZE);
        center.maxWidthProperty().bind(Bindings.min(566, Bindings.max(400, widthProperty().multiply(0.51))));
        setAlignment(center, Pos.TOP_CENTER);
        center.translateYProperty().bind(heightProperty().multiply(0.26));

        notice.getStyleClass().add("notice");
        setAlignment(notice, Pos.BOTTOM_CENTER);
        setMargin(notice, new Insets(0, 0, 64, 0));
        notice.setVisible(false);
        dismiss.setOnFinished(event -> notice.setVisible(false));
        getChildren().addAll(wallpaper, shade, frost, header, center, notice);
        backgroundMenu();
        var settings = new Button("AI 设置", Icon.line(Icon.FILTER, 16));
        settings.setId("ai-settings");
        settings.setOnAction(e -> cloud.settings(""));
        settings.opacityProperty().bind(center.opacityProperty());
        setAlignment(settings, Pos.BOTTOM_LEFT);
        setMargin(settings, new Insets(0, 0, 21, 23));
        getChildren().add(settings);
        useImage(lake);
    }

    void focusInput() {
        prompt.requestFocus();
    }

    Region searchOrigin() {
        return fromWorkspace ? workspaceBubble : searchBubble;
    }

    void setControlsOpacity(double opacity) {
        center.setOpacity(opacity);
    }

    private void frostBehind(Region control) {
        var mask = new Rectangle();
        glassMask.getChildren().add(mask);
        Runnable fit = () -> {
            var bounds = sceneToLocal(control.localToScene(control.getLayoutBounds()));
            mask.setX(bounds.getMinX());
            mask.setY(bounds.getMinY());
            mask.setWidth(bounds.getWidth());
            mask.setHeight(bounds.getHeight());
            mask.setArcWidth(bounds.getHeight());
            mask.setArcHeight(bounds.getHeight());
        };
        control.localToSceneTransformProperty().addListener((o, old, value) -> fit.run());
        control.layoutBoundsProperty().addListener((o, old, value) -> fit.run());
    }

    private HBox taskBar(CloudPanel cloud) {
        prompt.setId("ai-query");
        prompt.setPromptText("想找什么文件？试试用一句话描述");
        prompt.setAccessibleText("输入任务");
        HBox.setHgrow(prompt, Priority.ALWAYS);
        var send = Icon.button("提交任务", Icon.UP);
        send.getStyleClass().add("send");
        send.disableProperty().bind(prompt.textProperty().map(String::isBlank));
        send.setOnAction(event -> {
            fromWorkspace = false;
            cloud.confirm(prompt.getText().strip());
        });
        prompt.setOnAction(event -> send.fire());
        var bar = new HBox(12, Icon.line(Icon.MESSAGE, 21), prompt, send);
        frostBehind(bar);
        bar.getStyleClass().add("task-bar");
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private void backgroundMenu() {
        var pick = Icon.button("更换背景", Icon.IMAGE);
        frostBehind(pick);
        pick.opacityProperty().bind(center.opacityProperty());
        pick.getStyleClass().add("pick");
        setAlignment(pick, Pos.BOTTOM_RIGHT);
        setMargin(pick, new Insets(0, 23, 21, 0));
        getChildren().add(pick);

        var menu = new Flyout(this, pick, Pos.BOTTOM_RIGHT);
        animatePicker(pick, menu);
        setMargin(menu, new Insets(0, 23, 69, 0));
        var title = new Label("首页背景");
        title.getStyleClass().add("panel-title");
        var choices = new HBox(12, preset("山间静湖", lake, menu), preset("远山草坡", hills, menu));
        var local = new Button("选择本地图片", Icon.line("M12 4v16M4 12h16", 16));
        local.setMaxWidth(Double.MAX_VALUE);
        local.getStyleClass().add("choose-local");
        local.setOnAction(event -> {
            menu.setVisible(false);
            chooseImage();
        });
        menu.getChildren().addAll(title, choices, local);
    }

    private void animatePicker(Button pick, Flyout menu) {
        // 右边缘保持静止，逐步露出整行文字，避免重排时出现省略号。
        var label = new Label("更换背景");
        label.setMinWidth(USE_PREF_SIZE);
        var slot = new StackPane(label);
        slot.setAlignment(Pos.CENTER_LEFT);
        setMargin(label, new Insets(0, 0, 0, 6));
        slot.setMinWidth(0);
        slot.setPrefWidth(0);
        slot.setOpacity(0);
        var clip = new Rectangle();
        clip.widthProperty().bind(slot.widthProperty());
        clip.heightProperty().bind(slot.heightProperty());
        slot.setClip(clip);
        var content = new HBox(pick.getGraphic(), slot);
        content.setAlignment(Pos.CENTER_LEFT);
        pick.setGraphic(content);

        var ease = Interpolator.SPLINE(0.36, 0, 0.3, 1);
        var reveal = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(slot.prefWidthProperty(), 0),
                        new KeyValue(slot.opacityProperty(), 0)),
                new KeyFrame(Duration.millis(235), new KeyValue(slot.prefWidthProperty(), 62, ease),
                        new KeyValue(slot.opacityProperty(), 1, Interpolator.EASE_BOTH)));
        reveal.setRate(-1.25);
        ChangeListener<Boolean> update = (o, old, value) -> {
            boolean expand = pick.isHover() || pick.isFocusVisible() || menu.isVisible();
            if (expand == (reveal.getRate() > 0)) return;
            reveal.setRate(expand ? 1 : -1.25);
            reveal.play();
        };
        pick.hoverProperty().addListener(update);
        pick.focusVisibleProperty().addListener(update);
        menu.visibleProperty().addListener(update);
    }

    private Button preset(String name, Image image, Flyout menu) {
        var picture = new ImageView(image);
        picture.setFitWidth(106);
        picture.setFitHeight(66);
        var clip = new Rectangle(106, 66);
        clip.setArcWidth(18);
        clip.setArcHeight(18);
        picture.setClip(clip);
        var choice = new Button(name, picture);
        choice.setContentDisplay(ContentDisplay.TOP);
        choice.getStyleClass().add("preset");
        menu.visibleProperty().addListener((o, old, show) ->
                choice.pseudoClassStateChanged(PseudoClass.getPseudoClass("selected"), image == selected));
        choice.setOnAction(event -> {
            useImage(image);
            menu.setVisible(false);
        });
        return choice;
    }

    private void chooseImage() {
        var dialog = new FileChooser();
        dialog.setTitle("选择首页背景");
        dialog.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片", "*.png", "*.jpg", "*.jpeg"));
        File file = dialog.showOpenDialog(getScene().getWindow());
        if (file != null) loadBackground(file);
    }

    private void loadBackground(File file) {
        var image = new Image(file.toURI().toString(), 2560, 1600, true, true, true);
        loading = image;
        image.progressProperty().addListener((o, old, progress) -> {
            if (progress.doubleValue() == 1 && loading == image) {
                loading = null;
                if (image.isError()) message("无法打开图片，请选择 JPG 或 PNG");
                else useImage(image);
            }
        });
    }

    private void useImage(Image image) {
        loading = null;
        selected = image;
        var cover = new BackgroundSize(-1, -1, false, false, false, true);
        wallpaper.setBackground(new Background(new BackgroundImage(image, BackgroundRepeat.NO_REPEAT,
                BackgroundRepeat.NO_REPEAT, BackgroundPosition.CENTER, cover)));
    }

    private void message(String text) {
        notice.setText(text);
        notice.setVisible(true);
        dismiss.playFromStart();
    }
}
