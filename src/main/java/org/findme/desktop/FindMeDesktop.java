package org.findme.desktop;

import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

/** 只有无参数启动或 desktop 命令才加载 JavaFX 窗口。 */
public final class FindMeDesktop extends Application {
    private WindowFrame frame;
    private HomePage home;
    private SearchPage search;

    public static void launchDesktop() {
        launch(FindMeDesktop.class);
    }

    @Override
    public void start(Stage stage) {
        stage.initStyle(StageStyle.TRANSPARENT);
        stage.setTitle("FindMe");
        var bounds = Screen.getPrimary().getVisualBounds();
        stage.setMinWidth(Math.min(800, bounds.getWidth()));
        stage.setMinHeight(Math.min(520, bounds.getHeight()));
        frame = new WindowFrame(stage);
        var scene = new Scene(frame, Math.min(1120, bounds.getWidth() * 0.92),
                Math.min(700, bounds.getHeight() * 0.91), Color.TRANSPARENT);
        scene.getStylesheets().add(getClass().getResource("findme.css").toExternalForm());
        home = new HomePage(frame, this::openSearch);
        frame.getChildren().add(home);
        stage.setScene(scene);
        stage.show();
        home.focusInput();
    }

    private void openSearch() {
        if (search == null) {
            search = new SearchPage(frame, () -> {
                frame.getChildren().setAll(home);
                home.focusInput();
            });
        }
        frame.getChildren().setAll(search);
        search.focusInput();
    }

    @Override
    public void stop() {
        if (search != null) {
            search.close();
        }
    }
}
