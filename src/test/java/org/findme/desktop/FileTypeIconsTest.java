package org.findme.desktop;

import javafx.scene.image.Image;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class FileTypeIconsTest {
    @TempDir Path directory;
    // 用队列代替 JavaFX 事件循环，显式控制后台任务完成和界面回调之间的时机。
    private final LinkedBlockingQueue<Runnable> ui = new LinkedBlockingQueue<>();
    private final List<Image> received = new ArrayList<>();

    private Runnable nextCallback() throws InterruptedException {
        var callback = ui.poll(10, TimeUnit.SECONDS);
        assertNotNull(callback, "没有收到图标加载结果");
        return callback;
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void sharesOneRealWindowsIconAndRemovesTheEmptySample() throws Exception {
        var other = Files.writeString(directory.resolve("保留.txt"), "原文件");
        try (var icons = new FileTypeIcons(directory, ui::add)) {
            icons.request("TXT", received::add);
            icons.request("txt", received::add);
            var callback = nextCallback();
            assertTrue(received.isEmpty());
            callback.run();
            icons.request("Txt", received::add);
            assertEquals(3, received.size());
            Image icon = received.getFirst();
            assertNotNull(icon);
            assertSame(icon, received.get(1));
            assertSame(icon, received.get(2));
            assertEquals(32, icon.getWidth());
            assertEquals(32, icon.getHeight());
            assertTrue(IntStream.range(0, 32 * 32)
                    .anyMatch(i -> icon.getPixelReader().getArgb(i % 32, i / 32) >>> 24 != 0));
            assertTrue(ui.isEmpty());
        }
        try (var files = Files.list(directory)) {
            assertEquals(List.of(other), files.toList());
        }
        assertEquals("原文件", Files.readString(other));
    }

    @Test
    void neverAcceptsPathsAsExtensions() {
        try (var icons = new FileTypeIcons(directory, ui::add)) {
            for (String invalid : List.of("../test", "C:\\资料", "txt:内容", "a".repeat(300))) {
                icons.request(invalid, received::add);
            }
            assertEquals(4, received.size());
            received.forEach(image -> assertNull(image));
            assertTrue(ui.isEmpty());
        }
    }

    @Test
    void cachesFailuresAndEvictsTheLeastRecentlyUsedType() throws Exception {
        try (var icons = new FileTypeIcons(directory.resolve("不存在"), ui::add)) {
            for (int i = 0; i < 128; i++) {
                icons.request("type" + i, received::add);
                nextCallback().run();
            }
            icons.request("type0", received::add);
            assertEquals(129, received.size());
            assertNull(received.getLast());
            icons.request("type128", received::add);
            nextCallback().run();
            icons.request("type0", received::add);
            icons.request("type1", received::add);
            assertEquals(131, received.size());
            nextCallback().run();
            assertEquals(132, received.size());
        }
    }

    @Test
    void ignoresAnAlreadyQueuedCallbackAfterClosing() throws Exception {
        Runnable callback;
        try (var icons = new FileTypeIcons(directory.resolve("不存在"), ui::add)) {
            icons.request("pdf", received::add);
            callback = nextCallback();
        }
        callback.run();
        assertTrue(received.isEmpty());
    }
}
