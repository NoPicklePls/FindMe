package org.findme.desktop;

import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.findme.storage.*;
import org.findme.storage.FilingStore.*;
import org.findme.desktop.FilingQueue.*;

import java.util.*;

import static org.findme.desktop.OrganizePanel.line;

/** 工作区内的整理面板。联网任务只排队，保存和撤销均由本地完成。 */
final class FilingControls {
    private final WorkspacePage page;
    private final WorkspaceDialogs dialogs;
    private final FilingQueue queue;
    private final Button progress = new Button();
    FilingControls(WorkspacePage page, WorkspaceDialogs dialogs, FilingQueue queue) {
        this.page = page;
        this.dialogs = dialogs;
        this.queue = queue;
        progress.setId("filing-progress");
        progress.getStyleClass().add("ws-toggle");
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.managedProperty().bind(progress.visibleProperty());
        progress.setOnAction(e -> open());
        queue.observe(k -> {
            if (!page.isVisible() || page.data == null || page.data.active() == null || !k.equals(key())) return;
            status();
            if (!queue.busy(k)) page.refresh(false);
        });
    }
    void attach(WorkspaceStore store, ScanRepository repo) { queue.attach(store, repo); }
    private Key key() { return new Key(page.repository,page.data.active().id()); }
    Button button() {
        var b = WorkspacePage.button("智能整理","ws-toggle",this::open);
        b.setId("ws-filing");
        return b;
    }

    Button status() {
        var k = key();
        String message = !queue.busy(k) && queue.draft(k) != null
                ? "分类方案已生成，点击查看并确认" : queue.status(k);
        progress.setVisible(!message.isBlank());
        progress.setText(message + (queue.busy(k) ? "    ·    管理任务" : "    ›"));
        progress.setTooltip(new Tooltip(progress.getText()));
        return progress;
    }

    void sidebar(VBox side) {
        long total = page.data.history().stream().filter(e -> e.state().equals("待确认")).count();
        if (total == 0) return;
        var pending = WorkspacePage.button("待确认  ·  " + total,"ws-review",() -> history(true));
        pending.setId("filing-pending");
        pending.getStyleClass().add("ws-pending");
        pending.setMaxWidth(Double.MAX_VALUE);
        side.getChildren().add(pending);
    }

    static TextArea instructions(String text) {
        var box = new TextArea(text);
        box.setId("ws-instructions");
        box.setWrapText(true);
        box.setPrefRowCount(3);
        box.setMinHeight(66);
        box.setPromptText("例如，先按课程分类，再区分课件、作业和实验报告。");
        return box;
    }

    private static Label note(String value) {
        var label = new Label(value);
        label.getStyleClass().add("source-muted");
        label.setWrapText(true);
        return label;
    }

    private void open() {
        Key k = key();
        if (queue.busy(k)) {
            dialogs.present("正在整理",new VBox(10,new Label(queue.status(k)),note("取消会停止后续请求，保留已完成的分类。")),
                    "取消任务",() -> { queue.cancel(k); page.cancelDialog(); },true,"继续后台整理",page::cancelDialog);
            return;
        }
        var draft = queue.draft(k);
        if (draft != null && draft.settings().equals(page.data.settings())) { preview(k,draft); return; }
        var prefs = page.data.settings();
        var rules = instructions(prefs.instructions());
        var auto = new CheckBox("新增文件自动归类");
        auto.setSelected(prefs.automatic());
        var tags = new CheckBox("生成内容标签");
        tags.setSelected(prefs.tags());
        var settings = new VBox(9,new Label("工作区整理要求（可选，最多 500 字）"), rules, line(24,auto,tags));
        var help = note(queue.enabled() ? "要求随请求发送。生成方案最多使用 60 个文件名，保留手动分类。"
                : "如需联网整理，请先在首页 AI 设置中启用工作区云端整理。");
        var operations = new FlowPane(6,8);
        var store = new FilingStore(k.repo());
        java.util.function.Consumer<Mode> run = mode -> {
            var next = new Settings(rules.getText(),auto.isSelected(),tags.isSelected());
            page.save(() -> {
                store.configure(k.space(),next);
                if (mode != null && !queue.enqueue(k,mode,null)) throw new IllegalArgumentException("暂时无法加入队列，请稍后重试");
            },mode == null ? "已保存整理要求" : "已加入整理队列");
        };
        var actions = new LinkedHashMap<String,Mode>();
        actions.put("生成分类方案",Mode.OUTLINE);
        actions.put("整理未分类",Mode.PENDING);
        actions.put("重新整理",Mode.ALL);
        actions.put("重试失败项",Mode.RETRY);
        for (var action : actions.entrySet()) {
            var b = WorkspacePage.button(action.getKey(),"ws-toggle",() -> {
                if (rules.getLength() > 500) { dialogs.error("整理要求最多 500 字"); return; }
                run.accept(action.getValue());
            });
            b.setDisable(!queue.enabled() || action.getValue()!=Mode.OUTLINE && page.data.view().categories().isEmpty());
            operations.getChildren().add(b);
        }
        var log = WorkspacePage.button("整理记录与撤销","source-link",() -> history(false));
        var review = WorkspacePage.button("待确认","source-link",() -> history(true));
        var content = new VBox(12,settings,help,operations,note("整理操作会保存设置，每份最多两次请求。重新整理包含已自动归类的文件。"),line(8,review,log));
        dialogs.present("智能整理 · " + page.data.active().name(),content,"保存设置",() -> {
            if (rules.getLength() > 500) dialogs.error("整理要求最多 500 字");
            else run.accept(null);
        },false,"关闭",page::cancelDialog);
    }

    private void preview(Key k, Draft draft) {
        var paths = new TextArea(String.join("\n",draft.paths()));
        paths.setId("filing-outline");
        paths.setPrefRowCount(7);
        var apply = new CheckBox("确认后整理未分类文件");
        apply.setSelected(queue.enabled());
        apply.setDisable(!queue.enabled());
        var body = new VBox(12,note("每行一个分类，子分类用 / 分隔。可改名、删除建议行，重复路径会合并。已有分类保留。"),paths,apply);
        dialogs.present("确认分类方案",body,"应用方案",() -> {
            String text = paths.getText();
            boolean start = apply.isSelected();
            page.save(() -> {
                new FilingStore(k.repo()).applyOutline(k.space(),text);
                queue.discard(k);
                if (start) queue.enqueue(k,Mode.PENDING,null);
            },"分类方案已应用");
        },false,"放弃方案",() -> { queue.discard(k); status(); page.cancelDialog(); });
    }

    private void history(boolean pending) {
        var k = key();
        var entries = new ListView<Entry>();
        entries.setId("filing-entries");
        entries.setPrefHeight(190);
        entries.setMinHeight(84);
        entries.setPlaceholder(new Label(pending ? "暂时没有待确认建议" : "暂无整理记录"));
        entries.getItems().setAll(page.data.history().stream().filter(e -> !pending || e.state().equals("待确认")).toList());
        entries.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Entry e, boolean empty) {
                super.updateItem(e,empty);
                setText(empty ? null : e.state() + "    " + e.name());
                setTooltip(empty ? null : new Tooltip(e.time() + "  " + e.name()));
            }
        });
        var detail = note("");
        detail.setMaxHeight(66);
        var tools = new HBox(6);
        tools.setAlignment(Pos.CENTER_LEFT);
        entries.getSelectionModel().selectedItemProperty().addListener((o,old,e) -> {
            tools.getChildren().clear();
            if (e == null) return;
            String info = e.reason() + (e.tags().isEmpty() ? "" : "  ·  " + e.tags());
            detail.setText(info);
            detail.setTooltip(new Tooltip(e.time() + "\n" + info));
            var item = page.data.view().items().stream().filter(i -> i.revision().equals(e.revision())).findFirst();
            if (!e.current() || item.isEmpty()) return;
            List<String> options = switch (e.state()) {
                case "待确认" -> List.of("采纳","忽略");
                case "已归类","已确认","已忽略" -> List.of("撤销");
                default -> List.of();
            };
            for (String action : options) tools.getChildren().add(WorkspacePage.button(action,"ws-toggle",() ->
                    page.save(() -> new FilingStore(k.repo()).resolve(item.get(),e.id(),action),"已" + action)));
            tools.getChildren().add(WorkspacePage.button("手动调整","source-link",() -> dialogs.edit(item.get())));
        });
        entries.getSelectionModel().selectFirst();
        var body = new VBox(10,entries,detail,tools);
        VBox.setVgrow(entries,Priority.ALWAYS);
        body.setMinHeight(0);
        dialogs.present(pending ? "待确认" : "整理记录",body,"完成",page::cancelDialog,false,null,null);
    }
}
