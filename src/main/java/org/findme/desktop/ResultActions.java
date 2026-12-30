package org.findme.desktop;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.findme.service.FileActions.Action;
import org.findme.service.FileActions;
import org.findme.service.LibrarySearch.Result;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.sql.SQLException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 所有入口共用同一套操作。菜单和确认框始终绑定用户当时选择的文件。 */
final class ResultActions implements AutoCloseable {
    private static final String OPEN = "M14 4h6v6M20 4l-9 9M10 5H6a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2v-5";
    private static final String COPY = "M8 10a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2zM4 16H3V5a2 2 0 0 1 2-2h11v1";
    private final Supplier<ScanRepository> current;
    private final FileActions service;
    private final Predicate<String> clipboard;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Label notice = new Label();
    private final PauseTransition timeout = new PauseTransition();
    private final StackPane prompt = new StackPane();
    private ContextMenu menu;
    private BiConsumer<OrganizePanel.Tab, Result> organize;
    private boolean busy;
    private boolean closed;

    ResultActions(Supplier<ScanRepository> current) {
        this(current, new FileActions(), text -> {
            var content = new ClipboardContent();
            content.putString(text);
            return Clipboard.getSystemClipboard().setContent(content);
        });
    }

    ResultActions(Supplier<ScanRepository> current, FileActions service, Predicate<String> clipboard) {
        this.current = current;
        this.service = service;
        this.clipboard = clipboard;
        notice.getStyleClass().add("file-notice");
        notice.setVisible(false);
        notice.setMouseTransparent(true);
        notice.setWrapText(true);
        notice.setMaxWidth(Label.USE_PREF_SIZE);
        notice.setMaxHeight(Label.USE_PREF_SIZE);
        StackPane.setAlignment(notice, Pos.BOTTOM_CENTER);
        StackPane.setMargin(notice, new Insets(0, 20, 92, 20));
        timeout.setOnFinished(e -> notice.setVisible(false));
        prompt.getStyleClass().add("source-overlay");
        prompt.setVisible(false);
        prompt.managedProperty().bind(prompt.visibleProperty());
    }

    void attach(StackPane page, VBox content, SourceManager manager, OrganizePanel panel,
                BiConsumer<OrganizePanel.Tab, Result> organize) {
        this.organize = organize;
        page.getChildren().addAll(notice, prompt);
        content.disableProperty().bind(manager.visibleProperty().or(prompt.visibleProperty()).or(panel.visibleProperty()));
        panel.disableProperty().bind(prompt.visibleProperty());
        content.disabledProperty().addListener((o, old, disabled) -> {
            if (disabled) notice.setVisible(false);
        });
        page.visibleProperty().addListener((o, old, showing) -> {
            if (!showing) {
                hideMenu();
                notice.setVisible(false);
            }
        });
    }

    boolean confirming() {
        return prompt.isVisible();
    }

    void blockWhileConfirming(WorkspacePage workspace) {
        prompt.visibleProperty().addListener((observable, old, visible) -> workspace.setDisable(visible));
    }

    void hideMenu() {
        if (menu != null) menu.hide();
    }

    ContextMenu menu(Result row, boolean copyOnly) {
        hideMenu();
        menu = new ContextMenu();
        menu.getStyleClass().add("file-menu");
        if (!copyOnly) {
            menu.getItems().addAll(item("打开文件", "Enter", row, Action.OPEN),
                    item("打开所在位置", "Ctrl+Enter", row, Action.REVEAL), new SeparatorMenuItem());
        }
        menu.getItems().addAll(item("复制完整路径", "Ctrl+C", row, Action.COPY_PATH),
                item("复制文件名", "Ctrl+Shift+C", row, Action.COPY_NAME));
        if (!copyOnly && organize != null) {
            var similar = new MenuItem("查找相似版本");
            similar.setOnAction(e -> organize.accept(OrganizePanel.Tab.VERSIONS, row));
            var add = new MenuItem("加入工作区…");
            add.setOnAction(e -> organize.accept(OrganizePanel.Tab.WORKSPACE, row));
            menu.getItems().addAll(new SeparatorMenuItem(), similar, add);
        }
        menu.setOnHidden(e -> menu = null);
        return menu;
    }

    private MenuItem item(String name, String shortcut, Result row, Action action) {
        // 快捷键仅在结果列表中生效，避免覆盖输入框自己的复制操作。
        var label = new Label(name);
        label.setMinWidth(95);
        var hint = new Label(shortcut);
        hint.getStyleClass().add("file-key");
        var line = new HBox(18, label, hint);
        line.setAlignment(Pos.CENTER_LEFT);
        var item = new CustomMenuItem(line, true);
        item.setText(name);
        item.setOnAction(e -> execute(row, action));
        return item;
    }

    HBox toolbar(Result row) {
        return toolbar(row, () -> {});
    }

    HBox toolbar(Result row, Runnable opened) {
        var open = new Button("打开文件", Icon.line(OPEN, 16));
        open.getStyleClass().add("file-open");
        open.setOnAction(e -> execute(row, Action.OPEN, opened));
        var reveal = new Button("打开所在位置", Icon.line(Icon.FOLDER, 16));
        reveal.setOnAction(e -> execute(row, Action.REVEAL));
        var copy = Icon.button("复制文件信息", COPY);
        copy.getStyleClass().add("file-copy");
        copy.setTooltip(new Tooltip("复制完整路径或文件名"));
        copy.setOnAction(e -> menu(row, true).show(copy, Side.TOP, 0, -5));
        var bar = new HBox(8, open, reveal, copy);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("file-toolbar");
        return bar;
    }

    void execute(Result row, Action action) {
        execute(row, action, () -> {});
    }

    private void execute(Result row, Action action, Runnable opened) {
        if (row == null || busy || closed || confirming()) return;
        var repository = current.get();
        if (repository == null) {
            feedback("当前文件库不可用，请重新选择文件", true);
            return;
        }
        if (action == Action.OPEN && FileActions.requiresConfirmation(row.file())) {
            confirm(row, () -> submit(repository, row, action, opened));
        } else submit(repository, row, action, opened);
    }

    private void confirm(Result row, Runnable open) {
        var previous = prompt.getScene().getFocusOwner();
        var title = new Label("确认打开此文件？");
        title.getStyleClass().add("heading");
        var warning = new Label("此类型的文件可能运行程序、执行脚本或跳转到其他位置。请确认你信任文件来源。");
        warning.setWrapText(true);
        var path = new Label(row.file().path().toString());
        path.getStyleClass().add("source-muted");
        path.setWrapText(true);
        path.setMaxHeight(100);
        path.setTooltip(new Tooltip(path.getText()));
        var cancel = new Button("取消");
        cancel.getStyleClass().add("source-link");
        var proceed = new Button("继续打开");
        proceed.getStyleClass().add("source-primary");
        var buttons = new HBox(12, cancel, proceed);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        var card = new VBox(14, title, warning, path, buttons);
        card.getStyleClass().add("source-panel");
        card.setPadding(new Insets(28));
        card.setMaxSize(440, VBox.USE_PREF_SIZE);
        Runnable dismiss = () -> {
            prompt.setVisible(false);
            prompt.getChildren().clear();
            if (previous != null) previous.requestFocus();
        };
        cancel.setOnAction(e -> dismiss.run());
        proceed.setOnAction(e -> {
            dismiss.run();
            open.run();
        });
        card.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                dismiss.run();
                e.consume();
            }
        });
        prompt.getChildren().setAll(card);
        prompt.setVisible(true);
        cancel.requestFocus();
    }

    private void submit(ScanRepository repository, Result row, Action action, Runnable opened) {
        busy = true;
        notice.setVisible(false);
        worker.execute(() -> {
            try {
                var value = service.perform(repository, row.file(), action);
                Platform.runLater(() -> {
                    busy = false;
                    if (closed || current.get() != repository) return;
                    if (action == Action.OPEN) opened.run();
                    if (value.isEmpty()) return;
                    try {
                        if (clipboard.test(value)) {
                            feedback(action == Action.COPY_NAME ? "已复制文件名" : "已复制完整路径", false);
                            return;
                        }
                    } catch (RuntimeException ignored) {
                        // 系统剪贴板可能正被其他程序占用。
                    }
                    feedback("剪贴板暂时不可用，请稍后再试", true);
                });
            } catch (IOException | SQLException | RuntimeException e) {
                Platform.runLater(() -> {
                    busy = false;
                    if (!closed && current.get() == repository) {
                        feedback(e instanceof IOException ? e.getMessage() : "文件库暂不可用，请稍后重试", true);
                    }
                });
            }
        });
    }

    void feedback(String text, boolean error) {
        notice.setText(text);
        notice.setVisible(true);
        timeout.setDuration(Duration.seconds(error ? 5 : 2));
        timeout.playFromStart();
    }

    @Override
    public void close() {
        closed = true;
        hideMenu();
        timeout.stop();
        worker.shutdownNow();
    }
}
