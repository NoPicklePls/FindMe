package org.findme.desktop;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.findme.ai.CloudModel;
import org.findme.ai.DeepSeekModel;
import org.findme.service.CloudSession;
import org.findme.service.FilingQueue;
import org.findme.service.SourceController;
import org.findme.service.TaskIntent;
import org.findme.workspace.FileClassifier;

import java.nio.file.Path;
import java.util.function.BiFunction;

/** 只有无参数启动或 desktop 命令才加载 JavaFX 窗口。 */
public final class FindMeDesktop extends Application {
    private WindowFrame frame;
    private HomePage home;
    private CloudSession cloud;
    private SettingsPanel settings;
    private final BiFunction<String, String, CloudModel> modelFactory;
    private SearchPage search;
    private SourceController sources;
    private boolean switching;
    private CloseBehavior closeBehavior;
    private static final Path LIBRARY = org.findme.AppPaths.LIBRARY;
    private final FileClassifier classifier;

    public FindMeDesktop() {
        this(null);
    }

    /** 可注入离线归类器供测试。桌面云端归类使用独立授权的 FilingQueue。 */
    public FindMeDesktop(FileClassifier classifier) {
        this(classifier, DeepSeekModel::new);
    }

    FindMeDesktop(FileClassifier classifier, BiFunction<String, String, CloudModel> modelFactory) {
        this.classifier = classifier;
        this.modelFactory = modelFactory;
    }

    public static void launchDesktop() {
        launch(FindMeDesktop.class);
    }

    @Override
    public void start(Stage stage) {
        stage.initStyle(StageStyle.TRANSPARENT);
        stage.setTitle("FindMe");
        closeBehavior = new CloseBehavior(stage, LIBRARY.resolve("settings.properties"));
        var bounds = Screen.getPrimary().getVisualBounds();
        stage.setMinWidth(Math.min(800, bounds.getWidth()));
        stage.setMinHeight(Math.min(520, bounds.getHeight()));
        frame = new WindowFrame(stage);
        var scene = new Scene(frame, Math.min(1120, bounds.getWidth() * 0.92),
                Math.min(700, bounds.getHeight() * 0.91), Color.TRANSPARENT);
        scene.getStylesheets().add(getClass().getResource("findme.css").toExternalForm());
        scene.getStylesheets().add(getClass().getResource("sources.css").toExternalForm());
        scene.getStylesheets().add(getClass().getResource("cloud.css").toExternalForm());
        cloud = new CloudSession(modelFactory, LIBRARY.resolve("ai.properties"), javafx.application.Platform::runLater);
        home = new HomePage(frame, () -> openSearch(false), () -> openSearch(true), text -> {
            if (switching) return;
            boolean task = TaskIntent.explicit(text);
            openSearch(task);
            if (task) search.taskSearch(text);
            else search.smartSearch(text);
        });
        settings = new SettingsPanel(home, cloud, closeBehavior);
        home.disableProperty().bind(settings.visibleProperty());
        home.settings.setOnAction(e -> { if (!switching) settings.open(); });
        frame.getChildren().addAll(home, settings);
        stage.setScene(scene);
        switching = true;
        home.setOpacity(0);
        stage.show();
        // 首页出现后即在后台核对授权来源，无需先打开查找页。
        sources = new SourceController(LIBRARY.resolve("index.db"), javafx.application.Platform::runLater);
        sources.start();
        new BubbleReveal(home, null, true,
                spread -> home.setControlsOpacity(BubbleReveal.fade((spread - 0.28) / 0.62)))
                .start(() -> switching = false);
        home.focusInput();
    }

    private void openSearch(boolean workspace) {
        if (switching) return;
        if (search == null) {
            search = new SearchPage(frame, () -> switchPage(false), sources, classifier, cloud);
            frame.getChildren().add(1, search);
            // 首次创建控件和排版的耗时不计入动画进度。
            frame.applyCss();
            frame.layout();
        }
        search.ordinarySearch();
        search.enter(workspace);
        switchPage(true);
    }

    private void switchPage(boolean entering) {
        if (switching) return;
        switching = true;
        home.setVisible(true);
        search.setVisible(true);
        home.setMouseTransparent(true);
        search.setMouseTransparent(true);
        if (!entering) search.cancelCloud();
        if (entering) search.focusInput();
        else home.focusInput();

        var reveal = new BubbleReveal(search, home.searchOrigin(), entering, spread -> {
            home.setControlsOpacity(1 - BubbleReveal.fade(spread / 0.29));
            search.setControlsOpacity(BubbleReveal.fade((spread - 0.48) / 0.48));
        });
        reveal.start(() -> {
            home.setVisible(!entering);
            search.setVisible(entering);
            home.setMouseTransparent(false);
            search.setMouseTransparent(false);
            switching = false;
        });
    }

    @Override
    public void stop() {
        if (settings != null) settings.close();
        if (cloud != null) cloud.close();
        if (closeBehavior != null) closeBehavior.close();
        if (search != null) {
            search.close();
        }
        if (sources != null) sources.close();
    }
}
