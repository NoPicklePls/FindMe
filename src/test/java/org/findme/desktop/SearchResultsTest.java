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
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.service.CloudSession;
import org.findme.service.FileActions;
import org.findme.service.LibrarySearch.Result;
import org.findme.service.LocalLibrary;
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

    @Test void onlyExplicitTasksReachModelAndNewWorkspacesCanStartFromResults() throws Exception {
        var root = Files.createDirectory(temp.resolve("复习"));
        Files.writeString(root.resolve("作业.txt"), "样例");
        var sent = new LinkedBlockingQueue<String>();
        var jobs = new LinkedBlockingQueue<Runnable>();
        try (var lib = new LocalLibrary(Files.createDirectory(temp.resolve("data")).resolve("demo.db"));
             var cloud = new CloudSession((model, key) -> (task, json) -> {
                 sent.add(json);
                 return """
                         {"action":"SEARCH","fileName":"作业","content":"","extension":"","modifiedWithinDays":0}
                         """;
             }, temp.resolve("prefs.properties"), Platform::runLater)) {
            long source = lib.add("资料", new ScanSource(root));
            lib.refresh(source, t -> {});
            var repo = lib.repository();
            assertTrue(cloud.replaceKey("mock-only", false));
            assertTrue(cloud.update(cloud.options().power(true).search(true, false)));
            try {
                fx(() -> {
                    activeActions = new ResultActions(() -> repo);
                    var frame = new WindowFrame(new javafx.stage.Stage());
                    workspace = new WorkspacePage(frame, jobs::add, () -> repo, activeActions, () -> {},
                            () -> {}, () -> java.util.Set.of(source), null, cloud);
                    frame.getChildren().add(workspace);
                    new Scene(frame, 1120, 700);
                    workspace.open(0, null);
                    workspace.submitTask("我要复习计算机网络");
                });
                drain(jobs);
                String request = sent.poll(5, TimeUnit.SECONDS);
                assertNotNull(request);
                assertTrue(request.contains("计算机网络"));
                assertFalse(request.contains("作业.txt"));
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (System.nanoTime() < until) {
                    drain(jobs);
                    var found = new java.util.concurrent.atomic.AtomicBoolean();
                    fx(() -> {
                        workspace.applyCss();
                        found.set(!workspace.lookupAll(".ws-choice").isEmpty());
                    });
                    if (found.get()) break;
                    Thread.sleep(20);
                }
                fx(() -> {
                    selectFile("作业.txt");
                    wsPress("新建工作区 · 1");
                    ((TextField) workspace.lookup("#ws-name")).setText("我的课设");
                    wsPress("创建并加入");
                });
                drain(jobs);
                var store = new WorkspaceStore(repo);
                assertEquals(1, store.files(store.list().getFirst().id()).size());
                fx(() -> {
                    workspace.refresh(false);
                    ((TextField) workspace.lookup("#ws-query")).setText("仅输入");
                });
                drain(jobs);
                assertNull(sent.poll(200, TimeUnit.MILLISECONDS));
            } finally {
                fx(() -> { workspace.close(); activeActions.close(); });
            }
        }
    }

    @Test void recommendationSelectionAndReviewSurviveRefreshWithoutResending() throws Exception {
        var root = Files.createDirectory(temp.resolve("资料"));
        var course = Files.createDirectory(root.resolve("Java课设"));
        Files.writeString(course.resolve("答辩通知.txt"), "时间与地点");
        Files.writeString(course.resolve("现场问答.txt"), "答辩准备");
        Files.writeString(course.resolve("课程草稿.txt"), "只作为备选");
        Files.writeString(root.resolve("生涯发展报告.txt"), "曾在课程设计中做过演示。");
        Files.writeString(root.resolve("一封信.txt"), "谢谢你的演示。");
        var calls = new LinkedBlockingQueue<String>();
        var jobs = new LinkedBlockingQueue<Runnable>();
        try (var lib = new LocalLibrary(Files.createDirectory(temp.resolve("data")).resolve("demo.db"));
             var cloud = new CloudSession((model, key) -> (task, json) -> {
                 calls.add(task.name());
                 if (task == org.findme.ai.CloudModel.Task.SEARCH) return """
                         {"action":"SEARCH","fileName":"","content":"","extension":"","modifiedWithinDays":0,
                          "topic":"Java","related":["课设","课程设计"],"purpose":"答辩","purposeTerms":["演示","问答"]}
                         """;
                 var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                 var reply = mapper.createObjectNode();
                 var choices = reply.putArray("choices");
                 reply.putArray("more");
                 for (var candidate : mapper.readTree(json).get("candidates")) {
                     var name = candidate.get("name").asText();
                     if (name.contains("问答") || name.contains("通知") || name.contains("草稿")) {
                         choices.addObject().put("id", candidate.get("id").asInt())
                                 .put("level", name.contains("草稿") ? "possible" : "high").put("reason", "课设材料");
                     }
                 }
                 return reply.toString();
             }, temp.resolve("prefs.properties"), Platform::runLater)) {
            long source = lib.add("资料", new ScanSource(root, org.findme.access.AccessLevel.CONTENT,
                    java.util.Map.of(), java.util.Set.of(), true));
            lib.refresh(source, t -> {});
            var repo = lib.repository();
            var store = new WorkspaceStore(repo);
            long id = store.create("Java课程设计").id();
            store.add(id, repo.files(source).stream().filter(f -> f.fileName().equals("答辩通知.txt")).findFirst().orElseThrow());
            assertTrue(cloud.replaceKey("mock-only", false));
            assertTrue(cloud.update(cloud.options().power(true).search(true, true)));
            try {
                fx(() -> {
                    activeActions = new ResultActions(() -> repo);
                    var frame = new WindowFrame(new javafx.stage.Stage());
                    workspace = new WorkspacePage(frame, jobs::add, () -> repo, activeActions, () -> {},
                            () -> {}, () -> java.util.Set.of(source), null, cloud);
                    frame.getChildren().add(workspace);
                    var scene = new Scene(frame, 1120, 700);
                    for (String css : List.of("findme", "sources", "cloud", "file-actions"))
                        scene.getStylesheets().add(SearchPage.class.getResource(css + ".css").toExternalForm());
                    workspace.open(id, null);
                });
                drain(jobs);
                fx(() -> {
                    workspace.go(WorkspacePage.Mode.TASK);
                    workspace.applyCss();
                    assertEquals(3, workspace.lookupAll(".ws-choice").size());
                    assertNotNull(workspace.lookup("#ws-other-results"));
                    workspace.submitTask("我要准备java课设答辩");
                });
                var reviewed = new java.util.concurrent.atomic.AtomicBoolean();
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!reviewed.get() && System.nanoTime() < until) {
                    drain(jobs);
                    fx(() -> reviewed.set(workspace.lookupAll(".label").stream()
                            .anyMatch(n -> n instanceof javafx.scene.control.Label l && l.getText().equals("AI 已复核候选"))));
                    if (!reviewed.get()) Thread.sleep(20);
                }
                assertTrue(reviewed.get());
                fx(() -> {
                    drawWorkspace("reviewed");
                    assertEquals(2, workspace.lookupAll(".ws-choice").size());
                    var joined = workspace.lookupAll(".ws-choice").stream()
                            .filter(node -> node.lookup(".ws-check") == null).findFirst().orElseThrow();
                    joined.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                            4, 4, 4, 4, javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false,
                            false, false, false, false, false, true, new javafx.scene.input.PickResult(joined, 4, 4)));
                    assertNull(workspace.lookup("#ws-category"));
                    selectFile("现场问答.txt");
                    assertEquals(1, workspace.selection().size());
                    selectFile("现场问答.txt");
                    assertEquals(0, workspace.selection().size());
                    var master = workspace.lookupAll(".ws-check").stream()
                            .filter(n -> n instanceof javafx.scene.control.CheckBox box && box.getText().equals("全选推荐 · 1"))
                            .findFirst().orElseThrow();
                    ((javafx.scene.control.CheckBox) master).fire();
                    assertEquals("现场问答.txt", workspace.selection().files().getFirst().fileName());
                    assertEquals(1, workspace.selection().size());
                    ((Button) workspace.lookup("#ws-other-results")).fire();
                    workspace.applyCss();
                    assertEquals(3, workspace.lookupAll(".ws-choice").size());
                    workspace.go(WorkspacePage.Mode.OVERVIEW);
                    workspace.refresh(false);
                });
                drain(jobs);
                fx(() -> {
                    workspace.go(WorkspacePage.Mode.TASK);
                    workspace.applyCss();
                    assertEquals(2, workspace.lookupAll(".ws-choice").size());
                    assertEquals(1, workspace.selection().size());
                });
                assertEquals(List.of("SEARCH", "REVIEW"), List.copyOf(calls));
            } finally {
                fx(() -> { workspace.close(); activeActions.close(); });
            }
        }
    }

    @Test void taskAndPickerShareSelectionsAndUndoOnlyNewLinks() throws Exception {
        var root = Files.createDirectory(temp.resolve("资料"));
        for (String name : List.of("Java 课设答辩时间.txt", "检索性能对比.txt", "现场问答.txt", "课程设计报告.txt", "Java 源码.txt")) {
            var sample = Files.writeString(root.resolve(name), "课程设计和 Java 的测试用资料");
            // 固定修改时间，避免磁盘时间精度改变快照里的日期与结果排序。
            Files.setLastModifiedTime(sample, java.nio.file.attribute.FileTime.from(Instant.parse("2026-01-02T03:00:00Z")));
        }
        try (var lib = new LocalLibrary(Files.createDirectory(temp.resolve("data")).resolve("local.db"))) {
            long source = lib.add("我的课程", new ScanSource(root, org.findme.access.AccessLevel.CONTENT,
                    java.util.Map.of(), java.util.Set.of(), true));
            lib.refresh(source, t -> {});
            var repo = lib.repository();
            var store = new WorkspaceStore(repo);
            long id = store.create("Java 课程设计").id();
            for (var file : repo.files(source)) if (file.fileName().contains("报告") || file.fileName().contains("源码")) store.add(id, file);
            var jobs = new LinkedBlockingQueue<Runnable>();
            var cloud = new CloudSession((m,k) -> { throw new AssertionError(); }, temp.resolve("ai-test.properties"), Platform::runLater);
            try {
                fx(() -> {
                    activeActions = new ResultActions(() -> repo);
                    var frame = new WindowFrame(new javafx.stage.Stage());
                    workspace = new WorkspacePage(frame, jobs::add, () -> repo, activeActions, () -> {},
                            () -> {}, () -> java.util.Set.of(source), null, cloud);
                    frame.getChildren().add(workspace);
                    var scene = new Scene(frame, 1120, 700);
                    for (String css : List.of("findme", "sources", "cloud", "file-actions")) {
                        scene.getStylesheets().add(SearchPage.class.getResource(css + ".css").toExternalForm());
                    }
                    workspace.open(id, null);
                });
                drain(jobs);
                fx(() -> {
                    drawWorkspace("overview");
                    assertEquals(2, workspace.lookupAll(".ws-tile").size());
                    workspace.submitTask("我要准备明天的 Java 课设答辩");
                });
                drain(jobs);
                fx(() -> {
                    drawWorkspace("task");
                    assertTrue(workspace.lookupAll(".ws-choice").size() >= 3);
                    selectFile("Java 课设答辩时间.txt");
                    wsPress("继续选文件");
                });
                drain(jobs);
                fx(() -> {
                    var query = (TextField) workspace.lookup("#ws-query");
                    query.setText("检索");
                    selectFile("检索性能对比.txt");
                    query.setText("问答");
                    selectFile("现场问答.txt");
                    query.clear();
                    drawWorkspace("picker");
                    wsPress("按文件夹");
                    drawWorkspace("folders");
                    wsPress("已选 · 3");
                    drawWorkspace("basket");
                    ((Button) workspace.lookup("#ws-batch-add")).fire();
                });
                drain(jobs);
                assertEquals(5, store.files(id).size());
                fx(() -> {
                    drawWorkspace("joined");
                    wsPress("撤销");
                });
                drain(jobs);
                assertEquals(2, store.files(id).size());
                fx(() -> {
                    wsPress("全部文件");
                    drawWorkspace("list");
                    assertNotNull(workspace.lookup("#ws-filing"));
                    wsPress("添加文件");
                });
                drain(jobs);
                fx(() -> {
                    drawWorkspace("reopened");
                    wsPress("预览");
                });
                drain(jobs);
                fx(() -> {
                    var preview = (javafx.scene.control.Label) workspace.lookup(".ws-excerpt");
                    assertTrue(preview.getText().contains("Java"));
                    wsPress("选中并继续");
                    assertEquals(1, workspace.selection().size());
                    wsPress("按文件夹");
                    selectFile("资料");
                    assertEquals(3, workspace.selection().size());
                    workspace.go(WorkspacePage.Mode.TASK);
                    workspace.applyCss();
                    wsPress("另存为新工作区");
                    ((TextField) workspace.lookup("#ws-name")).setText("答辩材料");
                    wsPress("创建并加入");
                });
                drain(jobs);
                assertEquals(2, store.files(id).size());
                assertEquals(5, store.files(store.list().getLast().id()).size());
                fx(() -> {
                    assertEquals("答辩材料", workspace.data.active().name());
                    assertEquals(0, workspace.selection().size());
                    workspace.catalogChanged(true);
                });
                drain(jobs);
                fx(() -> assertEquals(0, workspace.selection().size()));
            } finally {
                fx(() -> {
                    if (workspace != null) workspace.close();
                    if (activeActions != null) activeActions.close();
                    cloud.close();
                });
            }
        }
    }

    private WorkspacePage workspace;

    private void wsPress(String name) {
        workspace.lookupAll(".button").stream().filter(n -> n instanceof Button b && name.equals(b.getText()))
                .map(Button.class::cast).findFirst().orElseThrow(() -> new AssertionError(name)).fire();
    }

    private void selectFile(String name) {
        workspace.applyCss();
        workspace.layout();
        var check = workspace.lookupAll(".ws-check").stream().filter(n -> ("选择 " + name).equals(n.getAccessibleText()))
                .map(javafx.scene.control.CheckBox.class::cast).findFirst().orElseThrow(() -> new AssertionError(name));
        assertFalse(check.isDisabled());
        check.fire();
    }

    private static void drain(LinkedBlockingQueue<Runnable> jobs) throws Exception {
        for (int i = 0; i < 12; i++) {
            fx(() -> {});
            var job = jobs.poll();
            if (job == null) return;
            job.run();
        }
        fail("工作区任务未结束");
    }

    private void drawWorkspace(String name) {
        var frame = workspace.getScene().getRoot();
        frame.applyCss();
        frame.layout();
        assertTrue(workspace.isVisible());
        if (!Boolean.getBoolean("ws.snap")) return;
        workspace.lookup(".ws-main").setOpacity(1);
        for (int width : new int[]{1120, 800}) {
            frame.resize(width, width == 800 ? 520 : 700);
            frame.applyCss();
            frame.layout();
            var image = frame.snapshot(null, null);
            int w = (int) image.getWidth(), h = (int) image.getHeight();
            var dest = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) dest.setRGB(x, y, image.getPixelReader().getArgb(x,y));
            try {
                javax.imageio.ImageIO.write(dest, "png", new java.io.File("target/ws-" + name + width + ".png"));
            } catch (Exception e) { throw new AssertionError(e); }
        }
    }
}
