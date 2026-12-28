package org.findme.desktop;

import javafx.application.Platform;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.AWTError;
import java.awt.AWTException;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.EventQueue;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** 默认完全退出。仅在用户开启后台运行且托盘图标注册成功后才隐藏主窗口。 */
final class CloseBehavior implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(CloseBehavior.class);
    private final Stage stage;
    private final Path settingsFile;
    private boolean enabled;
    private boolean trayRequested;
    private boolean closed;
    private TrayIcon icon; // 仅在 AWT 事件线程上读写。

    CloseBehavior(Stage stage, Path settingsFile) {
        this.stage = stage;
        this.settingsFile = settingsFile;
        try {
            enabled = readSetting(settingsFile) && available();
        } catch (IOException e) {
            LOG.warn("无法读取关闭偏好，本次关闭将完全退出", e);
        }
        stage.setOnCloseRequest(this::onCloseRequest);
    }

    boolean available() {
        try {
            return SystemTray.isSupported();
        } catch (AWTError | LinkageError | SecurityException e) {
            return false;
        }
    }

    boolean keepRunning() {
        return enabled;
    }

    void setKeepRunning(boolean enabled) throws IOException {
        if (enabled && !available()) throw new IOException("当前系统不支持托盘");
        saveSetting(settingsFile, enabled);
        this.enabled = enabled;
    }

    private void onCloseRequest(WindowEvent event) {
        if (!enabled || closed || !available()) return;
        event.consume();
        if (trayRequested) return;
        trayRequested = true;
        EventQueue.invokeLater(() -> {
            try {
                var candidate = createIcon();
                SystemTray.getSystemTray().add(candidate);
                icon = candidate;
                Platform.runLater(() -> {
                    if (closed) return;
                    if (!enabled) {
                        stage.close();
                        return;
                    }
                    Platform.setImplicitExit(false);
                    stage.hide();
                });
            } catch (AWTException | AWTError | RuntimeException e) {
                LOG.warn("系统托盘注册失败，正常退出 FindMe", e);
                Platform.runLater(stage::close);
            }
        });
    }

    private TrayIcon createIcon() {
        var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0x204151));
        g.fillRoundRect(0, 0, 32, 32, 12, 12);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawOval(7, 7, 14, 14);
        g.drawLine(19, 19, 25, 25);
        g.dispose();

        var menu = new PopupMenu();
        var open = new MenuItem("打开 FindMe");
        var quit = new MenuItem("退出 FindMe");
        menu.add(open);
        menu.add(quit);
        var tray = new TrayIcon(image, "FindMe", menu);
        tray.setImageAutoSize(true);
        tray.addActionListener(e -> Platform.runLater(this::restore));
        open.addActionListener(e -> Platform.runLater(this::restore));
        quit.addActionListener(e -> Platform.runLater(Platform::exit));
        return tray;
    }

    private void restore() {
        if (closed || stage.isShowing()) return;
        stage.show();
        stage.setIconified(false);
        stage.toFront();
        stage.requestFocus();
        Platform.setImplicitExit(true);
        trayRequested = false;
        EventQueue.invokeLater(this::removeIcon);
    }

    private void removeIcon() {
        if (icon != null) {
            SystemTray.getSystemTray().remove(icon);
            icon = null;
        }
    }

    @Override
    public void close() {
        closed = true;
        stage.setOnCloseRequest(null);
        if (trayRequested) EventQueue.invokeLater(this::removeIcon);
    }

    static boolean readSetting(Path file) throws IOException {
        return Boolean.parseBoolean(load(file).getProperty("keepRunning"));
    }

    static Properties load(Path file) throws IOException {
        var settings = new Properties();
        if (Files.notExists(file)) return settings;
        try (var in = Files.newBufferedReader(file)) {
            settings.load(in);
        } catch (IllegalArgumentException e) {
            throw new IOException("关闭偏好格式错误", e);
        }
        return settings;
    }

    static void saveSetting(Path file, boolean enabled) throws IOException {
        saveProperty(file, "keepRunning", Boolean.toString(enabled));
    }

    static synchronized void saveProperty(Path file, String name, String value) throws IOException {
        var settings = load(file);
        settings.setProperty(name, value);
        var directory = file.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        var temporary = Files.createTempFile(directory, "findme-", ".tmp");
        try {
            try (var out = Files.newBufferedWriter(temporary)) {
                settings.store(out, "FindMe");
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
