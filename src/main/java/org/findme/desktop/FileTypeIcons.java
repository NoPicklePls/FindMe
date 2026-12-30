package org.findme.desktop;

import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import javax.swing.Icon;
import javax.swing.filechooser.FileSystemView;
import java.awt.AWTError;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** 按扩展名获取系统图标。只把程序生成的空文件交给系统，避免访问搜索结果或读取缩略图。 */
final class FileTypeIcons implements AutoCloseable {
    private static final int SIZE = 32;
    private static final int LIMIT = 128;
    private static final Pattern EXTENSION = Pattern.compile("[\\p{L}\\p{N}+_-]{0,32}");
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Path temporary;
    private final Consumer<Runnable> dispatch;
    // 只有界面线程访问这两个集合。accessOrder=true 构成容量 128 的 LRU 缓存；空值也缓存，避免每次滚动都重试同一类型。
    private final LinkedHashMap<String, Image> cache = new LinkedHashMap<>(16, 0.75f, true);
    // 合并同一扩展名的并发请求，避免列表快速滚动时重复触发系统图标读取。
    private final Map<String, List<Consumer<Image>>> pending = new HashMap<>();
    private volatile boolean closed;

    FileTypeIcons() {
        this(Path.of(System.getProperty("java.io.tmpdir")), Platform::runLater);
    }

    FileTypeIcons(Path temporary, Consumer<Runnable> dispatch) {
        this.temporary = temporary;
        this.dispatch = dispatch;
    }

    void request(String extension, Consumer<Image> onReady) {
        if (closed) return;
        if (extension == null || !EXTENSION.matcher(extension).matches()) {
            onReady.accept(null);
            return;
        }
        String key = extension.toLowerCase(Locale.ROOT);
        if (cache.containsKey(key)) {
            onReady.accept(cache.get(key));
            return;
        }
        var waiting = pending.get(key);
        if (waiting != null) {
            waiting.add(onReady);
            return;
        }
        if (pending.size() >= LIMIT) {
            onReady.accept(null);
            return;
        }
        pending.put(key, new ArrayList<>(List.of(onReady)));
        worker.execute(() -> {
            if (closed) return;
            Image image = load(key);
            if (!closed) dispatch.accept(() -> complete(key, image));
        });
    }

    private void complete(String key, Image image) {
        if (closed) return;
        cache.put(key, image);
        if (cache.size() > LIMIT) cache.pollFirstEntry();
        for (var ready : pending.remove(key)) ready.accept(image);
    }

    private Image load(String key) {
        // 仅在临时目录创建空文件查询系统关联图标，用完立即删除，不接触真实用户文件。
        String suffix = key.isEmpty() ? "" : "." + key;
        try {
            Path sample = Files.createTempFile(temporary, "findme-icon-", suffix);
            try {
                return toImage(FileSystemView.getFileSystemView().getSystemIcon(sample.toFile(), SIZE, SIZE));
            } finally {
                Files.deleteIfExists(sample);
            }
        } catch (IOException | RuntimeException | AWTError | LinkageError e) {
            return null;
        }
    }

    private static Image toImage(Icon icon) {
        if (icon == null || icon.getIconWidth() <= 0 || icon.getIconHeight() <= 0) return null;
        var buffer = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        var graphics = buffer.createGraphics();
        try {
            graphics.scale((double) SIZE / icon.getIconWidth(), (double) SIZE / icon.getIconHeight());
            icon.paintIcon(null, graphics, 0, 0);
        } finally {
            graphics.dispose();
        }
        var image = new WritableImage(SIZE, SIZE);
        int[] pixels = buffer.getRGB(0, 0, SIZE, SIZE, null, 0, SIZE);
        image.getPixelWriter().setPixels(0, 0, SIZE, SIZE, PixelFormat.getIntArgbInstance(), pixels, 0, SIZE);
        return image;
    }

    @Override
    public void close() {
        closed = true;
        pending.clear();
        cache.clear();
        // 让正在读取的任务完成空文件清理，未开始的任务会直接返回。
        worker.shutdown();
    }
}
