package org.findme.desktop;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import org.findme.access.ScanSource;
import org.findme.desktop.LibrarySearch.Result;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceStore;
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
    void moreButtonFollowsPrimaryResultsAndResetsOnNewSearch() throws Exception {
        var main = new Result(FileMetadata.of(temp.resolve("证明.pdf"), 10, Instant.EPOCH, Instant.EPOCH),
                "资料", List.of());
        var other = new Result(FileMetadata.of(temp.resolve("附件.txt"), 10, Instant.EPOCH, Instant.EPOCH),
                "资料", List.of(), "正文含证明", true);
        fx(() -> {
            try (var actions = new ResultActions(() -> null);
                 var results = new SearchResults(actions, () -> {})) {
                var list = layout(results);
                results.ranked(true);
                results.showRanked(List.of(main, other), visible -> assertEquals(visible, list.getItems()));
                results.applyCss();
                results.layout();
                var more = (Button) results.lookup("#smart-more");
                assertEquals("展开其他可能结果", more.getText());
                assertTrue(more.isVisible() && more.getHeight() >= 40);
                assertEquals(list.getWidth(), more.getWidth(), 1);
                assertEquals(list.getLayoutY() + list.getFixedCellSize() + 8, more.getLayoutY(), 1);
                more.fire();
                assertEquals(2, list.getItems().size());
                assertEquals("收起其他可能结果", more.getText());
                more.fire();
                assertEquals(List.of(main), list.getItems());
                results.showRanked(List.of(other), visible -> {});
                assertTrue(list.getItems().isEmpty());
                more.fire();
                assertEquals(List.of(other), list.getItems());
                results.showRanked(List.of(main), visible -> {});
                assertFalse(more.isManaged());
            }
        });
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

    @Test
    void cancellingComparisonAndRefreshingSearchDoNotOverwriteWorkspaceEditor() throws Exception {
        var repository = new ScanRepository(temp.resolve("data/index.db"));
        var root = Files.createDirectory(temp.resolve("资料"));
        var source = new ScanSource(root);
        var file = FileMetadataReader.read(source, Files.createFile(root.resolve("作业.txt")));
        var other = FileMetadataReader.read(source, Files.createFile(root.resolve("复习.txt")));
        repository.replaceFiles(repository.saveSource(source), List.of(file, other));
        var first = new Result(file, "资料", List.of());
        var rows = List.of(first, new Result(other, "资料", List.of()));
        var jobs = new LinkedBlockingQueue<Runnable>();
        fx(() -> {
            activeActions = new ResultActions(() -> repository);
            panel = new OrganizePanel(jobs::add, activeActions, () -> {});
            new Scene(panel, 800, 520);
            panel.open(repository, null, rows, first, OrganizePanel.Tab.DUPLICATES);
            press("开始查重");
            press("工作区");
        });
        try {
            // 按提交顺序执行，第一项是切页时已取消的查重，第二项是读取工作区。
            jobs.remove().run();
            jobs.remove().run();
            fx(() -> {
                var name = (TextField) panel.lookup("#workspace-name");
                name.setText("Java 作业");
                panel.updated(List.of(first));
                assertEquals("Java 作业", name.getText());
                press("新建工作区");
                panel.updated(List.of(first));
            });
            runWriteAndRefresh(jobs);
            fx(() -> press("加入此工作区"));
            runWriteAndRefresh(jobs);
            var store = new WorkspaceStore(repository);
            long id = store.list().getFirst().id();
            assertEquals(List.of(file), store.files(id));
            fx(() -> press("移出工作区"));
            runWriteAndRefresh(jobs);
            assertTrue(store.files(id).isEmpty());
            assertTrue(Files.exists(file.path()));
        } finally {
            fx(() -> {
                panel.close();
                activeActions.close();
            });
        }
    }

    private void press(String text) {
        var button = panel.lookupAll(".button").stream()
                .filter(node -> node instanceof Button b && text.equals(b.getText()))
                .map(Button.class::cast).findFirst().orElseThrow(() -> new AssertionError(text));
        assertFalse(button.isDisabled());
        button.fire();
    }

    private static void runWriteAndRefresh(LinkedBlockingQueue<Runnable> jobs) throws Exception {
        jobs.remove().run();
        var refresh = jobs.poll(5, TimeUnit.SECONDS);
        assertNotNull(refresh);
        refresh.run();
        fx(() -> {}); // 等待界面线程处理完读取结果。
    }

    private OrganizePanel panel;
    private ResultActions activeActions;
    private SearchResults activeResults;
    private ListView<?> activeList;
}
