package org.findme.desktop;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import org.findme.access.ScanSource;
import org.findme.desktop.LibrarySearch.Result;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.ScanRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** 使用未显示的 JavaFX 场景，不打开文件、不访问系统剪贴板。 */
@EnabledOnOs(OS.WINDOWS)
class SearchResultsTest {
    @TempDir Path temp;

    @BeforeAll
    static void start() {
        Platform.startup(() -> Platform.setImplicitExit(false));
    }

    @AfterAll
    static void stop() {
        Platform.exit();
    }

    private static void fx(Runnable action) throws Exception {
        var work = new FutureTask<>(action, null);
        Platform.runLater(work);
        work.get(15, TimeUnit.SECONDS);
    }

    private static ListView<?> layout(SearchResults results) {
        var root = new StackPane(results);
        var scene = new Scene(root, 1120, 612);
        scene.getStylesheets().add(SearchResults.class.getResource("findme.css").toExternalForm());
        root.applyCss();
        root.layout();
        return (ListView<?>) root.lookup("#file-results");
    }

    @Test
    void reachesLastRowAndKeepsSelectionWhenReversingTwentyThousandResults() throws Exception {
        var rows = IntStream.range(0, 20_000).mapToObj(i -> new Result(
                FileMetadata.of(temp.resolve("报告" + i + ".txt"), i, Instant.EPOCH, Instant.EPOCH),
                "作业", List.of())).toList();
        fx(() -> {
            try (var actions = new ResultActions(() -> null);
                 var results = new SearchResults(actions, () -> {})) {
                var list = layout(results);
                results.show(rows.subList(5, 8));
                list.layout();
                results.show(rows);
                list.scrollTo(rows.size() - 1);
                list.layout();
                var cells = list.lookupAll(".list-cell");
                assertTrue(cells.size() < 50);
                assertTrue(cells.stream().anyMatch(node -> node instanceof ListCell<?> cell
                        && !cell.isEmpty() && cell.getIndex() == rows.size() - 1));
                list.getSelectionModel().selectLast();
                ((Button) results.lookup(".sort")).fire();
                assertEquals(0, list.getSelectionModel().getSelectedIndex());
                assertEquals(rows.getLast(), list.getSelectionModel().getSelectedItem());
            }
        });
    }

    @Test
    void enterAndCopyUseTheSelectedPathWhenNamesAreIdentical() throws Exception {
        var repository = new ScanRepository(temp.resolve("data/index.db"));
        var root = Files.createDirectory(temp.resolve("资料"));
        var source = new ScanSource(root);
        long id = repository.saveSource(source);
        var first = FileMetadataReader.read(source, Files.createFile(root.resolve("报告.txt")));
        var folder = Files.createDirectory(root.resolve("定稿"));
        var second = FileMetadataReader.read(source, Files.createFile(folder.resolve("报告.txt")));
        repository.replaceFiles(id, List.of(first, second));
        var launched = new LinkedBlockingQueue<Path>();
        var copied = new LinkedBlockingQueue<String>();
        var service = new FileActions((operation, path) -> launched.add(path));
        fx(() -> {
            var actions = new ResultActions(() -> repository, service, copied::offer);
            var results = new SearchResults(actions, () -> {});
            var list = layout(results);
            results.show(List.of(new Result(first, "资料", List.of()), new Result(second, "资料/定稿", List.of())));
            list.getSelectionModel().selectLast();
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.C, false, true, false, false));
            // 复制完成回到界面线程后再按回车，两个操作不能同时发起。
            activeList = list;
            activeActions = actions;
            activeResults = results;
        });
        try {
            assertEquals(second.path().toString(), copied.poll(10, TimeUnit.SECONDS));
            assertTrue(launched.isEmpty());
            fx(() -> activeList.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                    false, false, false, false)));
            assertEquals(second.path(), launched.poll(10, TimeUnit.SECONDS));
        } finally {
            fx(() -> {
                activeActions.close();
                activeResults.close();
            });
        }
    }

    private ResultActions activeActions;
    private SearchResults activeResults;
    private ListView<?> activeList;
}
