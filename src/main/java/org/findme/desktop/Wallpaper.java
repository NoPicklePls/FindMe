package org.findme.desktop;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import org.findme.AppPaths;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 首页与设置预览共用同一张图。只缓存选中的背景像素，不保存原始文件路径。 */
final class Wallpaper {
    enum Choice {
        LAKE("山间静湖"), HILLS("远山草坡"), LOCAL("自定义背景");
        final String title;
        Choice(String title) { this.title = title; }
    }
    private final Path settings = AppPaths.LIBRARY.resolve("settings.properties");
    private final Path cache = AppPaths.LIBRARY.resolve("wallpaper.png");
    final Image lake = preset("lake.jpg"), hills = preset("hills.jpg");
    final ReadOnlyObjectWrapper<Image> image = new ReadOnlyObjectWrapper<>(lake);
    final ReadOnlyBooleanWrapper busy = new ReadOnlyBooleanWrapper();
    Choice choice = Choice.LAKE;
    final javafx.beans.property.StringProperty warning = new javafx.beans.property.SimpleStringProperty();

    private static Image preset(String name) {
        return new Image(Wallpaper.class.getResource(name).toExternalForm());
    }

    void restore() {
        try {
            var last = Choice.valueOf(CloseBehavior.load(settings).getProperty("wallpaper", "LAKE"));
            if (last == Choice.LOCAL) load(cache, false);
            else show(last, last == Choice.LAKE ? lake : hills);
        } catch (IOException | IllegalArgumentException ex) {
            warning.set("无法恢复背景，已使用默认图片。");
        }
    }

    void select(Choice next) {
        if (busy.get() || next == Choice.LOCAL) return;
        try {
            CloseBehavior.saveProperty(settings, "wallpaper", next.name());
            show(next, next == Choice.LAKE ? lake : hills);
            Files.deleteIfExists(cache);
        } catch (IOException ex) {
            warning.set("无法保存背景或清理旧图片，请检查数据目录。");
        }
    }

    void choose(Window window) {
        var chooser = new FileChooser();
        chooser.setTitle("选择首页背景");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片", "*.png", "*.jpg", "*.jpeg"));
        var file = chooser.showOpenDialog(window);
        if (file != null) load(file.toPath(), true);
    }

    void load(Path file, boolean save) {
        if (busy.get()) return;
        busy.set(true);
        warning.set(null);
        Thread.ofPlatform().name("findme-wallpaper").start(() -> {
            try (var input = Files.newInputStream(file)) {
                Image local = new Image(input, 2560, 1600, true, true);
                if (local.isError() || local.getPixelReader() == null) throw new IOException("图片不可读");
                if (save) {
                    cache(local);
                    CloseBehavior.saveProperty(settings, "wallpaper", Choice.LOCAL.name());
                }
                Platform.runLater(() -> show(Choice.LOCAL, local));
            } catch (IOException | RuntimeException ex) {
                Platform.runLater(() -> warning.set(save ? "图片读取或保存失败，请换一张 JPG 或 PNG。"
                        : "无法恢复本地图片，已使用默认背景。"));
            } finally {
                Platform.runLater(() -> busy.set(false));
            }
        });
    }

    private void cache(Image local) throws IOException {
        int w = (int)local.getWidth(), h = (int)local.getHeight();
        var bitmap = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var pixels = ((java.awt.image.DataBufferInt) bitmap.getRaster().getDataBuffer()).getData();
        local.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), pixels, 0, w);
        Files.createDirectories(cache.getParent());
        var tmp = Files.createTempFile(cache.getParent(), "wallpaper-", ".tmp");
        try {
            try (var out = Files.newOutputStream(tmp)) {
                if (!ImageIO.write(bitmap, "png", out)) throw new IOException("PNG 编码失败");
            }
            Files.move(tmp, cache, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private void show(Choice selected, Image value) {
        choice = selected;
        warning.set(null);
        image.set(value);
    }
}
