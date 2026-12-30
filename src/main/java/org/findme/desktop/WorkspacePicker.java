package org.findme.desktop;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import org.findme.model.FileMetadata;
import org.findme.service.LibrarySearch.Result;
import org.findme.service.WorkspaceSelection.Row;
import org.findme.service.WorkspaceSelection;
import org.findme.service.WorkspaceTasks;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executor;

import static org.findme.desktop.OrganizePanel.line;
import static org.findme.desktop.WorkspaceOverview.*;
import static org.findme.desktop.WorkspacePage.Mode.*;
import static org.findme.desktop.WorkspacePage.button;

/** 任务推荐、文件库和已选清单共用勾选状态。只为当前页创建控件。 */
final class WorkspacePicker {
    private enum Tab { LIBRARY, FOLDER, SELECTED }
    private static final int PAGE = 6;
    private final WorkspacePage page;
    private final WorkspaceTasks tasks;
    private final SmartControls controls;
    private final Executor worker;
    private List<FileMetadata> library = List.of();
    private List<Path> roots = List.of();
    private List<Row> rows = List.of();
    private List<FileMetadata> pool = List.of();
    private final Map<Path, Result> evidence = new HashMap<>();
    private Tab tab = Tab.LIBRARY;
    private Tab previous = Tab.LIBRARY;
    private boolean task;
    private boolean other;
    private int weakCount;
    private Path folder;
    private String keyword = "";
    private String loading = "";
    private int offset, anchor = -1;
    private ScrollPane currentView;
    private boolean keepPosition;
    private boolean libraryViewReady;
    private Path focusFile;
    private volatile long generation;

    WorkspacePicker(WorkspacePage page, WorkspaceTasks tasks, Executor worker) {
        this.page = page;
        this.tasks = tasks;
        controls = new SmartControls(tasks.session());
        controls.toggle.setSelected(true);
        this.worker = worker;
    }

    void cancel() {
        generation++;
        currentView = null;
        focusFile = null;
        keepPosition = false;
        libraryViewReady = false;
        roots = List.of();
        library = List.of();
        rows = List.of();
        pool = List.of();
        evidence.clear();
    }

    void open() {
        cancel();
        tab = previous = Tab.LIBRARY;
        keyword = "";
        folder = null;
        reset();
        loading = "正在读取已授权的文件…";
        long ticket = generation;
        var online = page.onlineSources();
        var repo = page.repository;
        worker.execute(() -> {
            if (ticket != generation) return;
            try {
                var snapshot = WorkspaceSelection.load(repo, online);
                Platform.runLater(() -> {
                    if (ticket != generation || !page.picking()) return;
                    library = snapshot.files();
                    roots = snapshot.roots();
                    libraryViewReady = false;
                    int removed = page.selection().reconcile(library);
                    if (removed > 0) page.actions.feedback(removed + " 份文件已变更，请重新选择", true);
                    loading = "";
                    page.selectionChanged();
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (ticket != generation || !page.picking()) return;
                    loading = "读取失败，请检查文件来源后重新进入";
                    page.selectionChanged();
                });
            }
        });
    }

    private void reset() { offset = 0; anchor = -1; libraryViewReady = false; }
    void newTask() { other = false; reset(); }

    void filter(String value) {
        keyword = value;
        if (tab == Tab.SELECTED) tab = previous;
        reset();
        page.selectionChanged();
    }

    private void tab(Tab next) {
        if (next == Tab.SELECTED) {
            if (tab != next) previous = tab;
        } else folder = null;
        tab = next;
        reset();
        page.selectionChanged();
    }

    void all() {
        if (!(task && other) && !pool.isEmpty()) choose(pool, true);
    }

    private void choose(List<FileMetadata> files, boolean on) {
        keepPosition = true;
        page.selection().select(files, on);
        page.selectionChanged();
    }

    private void collect() {
        if (!task && tab != Tab.SELECTED && libraryViewReady) return;
        var draft = page.selection();
        evidence.clear();
        if (task) {
            weakCount = tasks.newCount(draft, true);
            if (weakCount == 0) other = false;
            var candidates = tasks.grouped(draft, other);
            candidates.forEach(result -> evidence.put(result.file().path(), result));
            rows = candidates.stream().map(result -> new Row(null, List.of(result.file()))).toList();
        } else if (tab == Tab.SELECTED) {
            rows = draft.files().stream().map(file -> new Row(null, List.of(file))).toList();
        } else {
            rows = WorkspaceSelection.rows(library, keyword, tab == Tab.FOLDER, folder, roots);
            libraryViewReady = true;
        }
        pool = rows.stream().flatMap(r -> r.files().stream()).filter(f -> !draft.member(f)).toList();
        offset = Math.min(offset, Math.max(0, rows.size() - 1) / PAGE * PAGE);
    }

    private Button tabButton(String name, Tab target) {
        return button(name, target == tab ? "ws-active-tab" : "ws-tab", () -> tab(target));
    }

    private CheckBox check(List<FileMetadata> files, String text) {
        var box = new CheckBox(text);
        var draft = page.selection();
        long n = files.stream().filter(draft::selected).count();
        box.setSelected(n > 0 && n == files.size());
        box.setIndeterminate(n > 0 && n < files.size());
        box.setDisable(files.isEmpty());
        box.getStyleClass().add("ws-check");
        return box;
    }

    void show(VBox main, boolean recommendations) {
        if (task != recommendations) newTask();
        task = recommendations;
        collect();
        var draft = page.selection();
        var heading = label(task ? "智能推荐" : "添加文件", "heading");
        heading.setMinWidth(Region.USE_PREF_SIZE);
        var target = page.data.active() == null ? "选择后创建工作区" : "至「" + page.data.active().name() + "」";
        var back = button("‹  返回概览", "source-link", () -> page.go(OVERVIEW));
        main.getChildren().setAll(line(10, heading, label(task ? tasks.title() : target, "source-muted"), space(), back));
        var master = check(pool, (task || !keyword.isBlank() || folder != null ? "全选匹配项" : "全选可添加项") + " · " + pool.size());
        master.setMinWidth(Region.USE_PREF_SIZE);
        master.setOnAction(e -> { anchor = -1; choose(pool, master.isSelected()); });
        if (task) {
            if (tasks.submitted()) main.getChildren().add(controls);
            else main.getChildren().add(label(tasks.source(), "source-muted"));
            String info = !tasks.status().isBlank() ? tasks.status() : other ? "相关性较低，可逐份挑选"
                    : pool.size() + " 份推荐  ·  " + (rows.size() - pool.size()) + " 份已在工作区";
            var tools = line(6, label(info, "source-muted"), space());
            if (!other && !pool.isEmpty()) {
                master.setText("全选推荐 · " + pool.size());
                tools.getChildren().add(master);
            }
            if (tasks.hasIgnored()) tools.getChildren().add(button("恢复忽略", "source-link", () -> {
                tasks.restore(); page.selectionChanged();
            }));
            main.getChildren().add(tools);
        } else {
            var tabs = line(2, tabButton("文件库", Tab.LIBRARY), tabButton("按文件夹", Tab.FOLDER),
                    tabButton("已选 · " + draft.size(), Tab.SELECTED));
            tabs.getStyleClass().add("ws-tabs");
            main.getChildren().add(line(6, tabs, space(), tab == Tab.SELECTED ?
                    button("清空已选", "source-link", () -> choose(pool, false)) : master));
            if (folder != null && tab == Tab.FOLDER) {
                main.getChildren().add(line(8, button("‹  上一级", "source-link", () -> {
                    folder = roots.contains(folder) ? null : folder.getParent();
                    reset(); page.selectionChanged();
                }), label(folder.toString(), "source-muted")));
            }
        }
        var body = new VBox(3);
        body.setMinWidth(0);
        if (rows.isEmpty()) {
            String empty = task ? (tasks.title().isEmpty() ? "在上方描述任务，例如「我要复习计算机网络」"
                    : weakCount > 0 ? "暂无把握较高的推荐，可查看下方其他可能结果" : "换个关键词，或从文件库继续选择")
                    : !loading.isBlank() ? loading : tab == Tab.SELECTED ? "还没有选择文件" : "没有匹配的文件，请检查搜索词或文件来源";
            body.getChildren().add(label(empty, "ws-empty"));
        }
        String last = "";
        for (int n = offset; n < Math.min(rows.size(), offset + PAGE); n++) {
            var row = rows.get(n);
            if (task) {
                var file = row.files().getFirst();
                var group = tasks.group(evidence.get(file.path()), draft);
                if (!last.equals(group)) body.getChildren().add(label(group, "ws-subtitle"));
                last = group;
            }
            body.getChildren().add(row(row, n));
        }
        var view = scroll(body);
        if (keepPosition && currentView != null) view.setVvalue(currentView.getVvalue());
        keepPosition = false;
        currentView = view;
        view.setId("ws-choices");
        main.getChildren().add(view);
        String hint = task ? "勾选后可继续从文件库补充" : switch (tab) {
            case FOLDER -> "勾选包含子目录内所有匹配且已授权的文件";
            case LIBRARY -> library.size() + " 份文件 · 已加入的文件会自动跳过";
            case SELECTED -> "汇总本次选择，取消勾选即可移除";
        };
        var pager = line(6, space());
        if (task && weakCount > 0) {
            var more = button(other ? "‹  返回推荐" : "查看其他可能结果 · " + weakCount, "ws-toggle", () -> {
                other = !other;
                reset();
                page.selectionChanged();
            });
            more.setId("ws-other-results");
            pager.getChildren().add(0, more);
        } else pager.getChildren().add(0, label(hint, "source-muted"));
        if (rows.size() > PAGE) {
            var prev = button("‹", "ws-toggle", () -> { offset -= PAGE; page.selectionChanged(); });
            var next = button("›", "ws-toggle", () -> { offset += PAGE; page.selectionChanged(); });
            prev.setAccessibleText("上一页");
            next.setAccessibleText("下一页");
            prev.setDisable(offset == 0);
            next.setDisable(offset + PAGE >= rows.size());
            pager.getChildren().addAll(prev, label((offset / PAGE + 1) + " / " + ((rows.size() + PAGE - 1) / PAGE), "source-muted"), next);
        }
        main.getChildren().addAll(pager, footer());
    }

    private Node footer() {
        var draft = page.selection();
        var footer = line(7);
        footer.getStyleClass().add("ws-footer");
        if (task) {
            var ignore = button("忽略所选", "source-link", () -> {
                var remove = pool.stream().filter(draft::selected).toList();
                remove.forEach(f -> tasks.ignore(f.path()));
                choose(remove, false);
            });
            ignore.setDisable(pool.stream().noneMatch(draft::selected));
            footer.getChildren().add(ignore);
            if (page.data.active() != null) footer.getChildren().add(button("另存为新工作区", "source-link",
                    () -> page.createFromSelection(true)));
            footer.getChildren().addAll(space(), button("继续选文件", "ws-toggle", page::pick));
        } else {
            if (tab == Tab.SELECTED) footer.getChildren().add(button("继续挑选", "ws-toggle", () -> {
                tab = previous;
                reset(); page.selectionChanged();
            }));
            else if (draft.size() > 0) footer.getChildren().add(button("查看已选  " + draft.size() + " 份  ›",
                    "ws-toggle", () -> tab(Tab.SELECTED)));
            else footer.getChildren().add(label("仅添加关联，原文件位置不变", "source-muted"));
            footer.getChildren().add(space());
            if (draft.size() > 0 && tab != Tab.SELECTED) footer.getChildren().add(button("清空", "source-link",
                    () -> { draft.clear(); page.selectionChanged(); }));
        }
        String title = page.data.active() == null ? "新建工作区" : "加入工作区";
        var add = button(title + (draft.size() > 0 ? " · " + draft.size() : ""), "source-primary", page::addSelected);
        add.setId("ws-batch-add");
        add.setDisable(draft.size() == 0 || !task && !loading.isBlank());
        footer.getChildren().add(add);
        return footer;
    }

    private void toggle(int index, boolean on, boolean shift) {
        if (index >= rows.size()) return;
        int start = shift && anchor >= 0 && anchor < rows.size() && (task || tab != Tab.SELECTED) ? anchor : index;
        anchor = index;
        focusFile = rows.get(index).files().getFirst().path();
        choose(rows.subList(Math.min(index, start), Math.max(index, start) + 1).stream()
                .flatMap(row -> row.files().stream()).toList(), on);
    }

    private Node row(Row row, int index) {
        var draft = page.selection();
        var file = row.files().getFirst();
        var available = row.files().stream().filter(f -> !draft.member(f)).toList();
        boolean group = row.folder() != null;
        var box = check(available, "");
        var result = evidence.get(file.path());
        String name = group ? Objects.toString(row.folder().getFileName(), row.folder().toString()) : file.fileName();
        Path directory = file.path().getParent();
        String location = directory.toString();
        for (var root : roots) {
            if (!directory.startsWith(root) || root.getFileName() == null) continue;
            location = root.getFileName().resolve(root.relativize(directory)).toString();
            break;
        }
        String reason = group ? available.size() + " 份可加入  ·  " + row.folder() : result != null ? result.reason()
                : location;
        box.setAccessibleText("选择 " + name);
        if (file.path().equals(focusFile)) {
            focusFile = null;
            Platform.runLater(() -> { if (box.getScene() != null && !box.isDisabled()) box.requestFocus(); });
        }
        box.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (e.isShiftDown() && e.getButton() == MouseButton.PRIMARY) {
                toggle(index, !box.isSelected(), true);
                e.consume();
            }
        });
        box.setOnAction(e -> toggle(index, box.isSelected(), false));
        var title = label(name, "source-name");
        title.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        var subtitle = label(reason, "source-muted");
        if (!group && result == null) {
            subtitle.setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
            subtitle.setTooltip(new Tooltip(directory.toString()));
        }
        var names = new VBox(4, title, subtitle);
        names.setMinWidth(0);
        HBox.setHgrow(names, Priority.ALWAYS);
        Node icon;
        if (group) icon = Icon.line(Icon.FOLDER, 24);
        else {
            var image = new ImageView();
            image.setFitWidth(26);
            image.setFitHeight(26);
            image.setPreserveRatio(true);
            page.icon(file.extension(), image::setImage);
            icon = image;
        }
        boolean joined = available.isEmpty();
        var marker = Icon.line("M4 12l5 5L20 6", 20);
        marker.setAccessibleText("已加入");
        var line = line(12, joined ? marker : box, icon, names);
        line.getStyleClass().add("ws-choice");
        if (box.isSelected() || box.isIndeterminate()) line.getStyleClass().add("ws-checked");
        line.setMinWidth(0);
        var action = button(group ? "查看  ›" : joined ? "管理" : "预览", "source-link", () -> {
            if (group) {
                folder = row.folder();
                reset(); page.selectionChanged();
            } else if (available.isEmpty()) {
                page.data.view().items().stream().filter(item -> item.file().path().equals(file.path()))
                        .findFirst().ifPresent(page::edit);
            } else page.preview(file, result == null ? "" : result.reason());
        });
        var size = label(group ? row.files().size() + " 份文件" : SearchResults.size(file.sizeBytes()), "source-muted");
        size.setMinWidth(Region.USE_PREF_SIZE);
        line.getChildren().addAll(size, action);
        if (joined) {
            var state = label(group ? "全部已加入" : "已加入", "source-muted");
            state.setMinWidth(Region.USE_PREF_SIZE);
            line.getChildren().add(1, state);
            return line;
        }
        line.setOnMouseClicked(e -> {
            if (e.getButton() != MouseButton.PRIMARY || !e.isStillSincePress()) return;
            for (Node n = e.getPickResult().getIntersectedNode(); n != null && n != line; n = n.getParent()) {
                if (n == box || n == action) return;
            }
            toggle(index, !box.isSelected(), e.isShiftDown());
        });
        return line;
    }
}
