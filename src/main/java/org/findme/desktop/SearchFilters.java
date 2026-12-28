package org.findme.desktop;

import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.findme.search.SearchFilter;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

final class SearchFilters {
    private static final long MIB = 1024 * 1024;
    private final ComboBox<String> folder = options("全部位置");
    private final ComboBox<String> type = options("不限", "PDF", "DOCX", "TXT");
    private final ComboBox<String> modified = options("不限", "今天", "近 7 天", "近 14 天");
    private final ComboBox<String> size = options("不限", "小于 1 MB", "1 MB 及以上");
    private final Button trigger = new Button("筛选", Icon.line(Icon.FILTER, 17));
    private boolean suggestedType, suggestedDays;

    Button button() {
        return trigger;
    }

    void locations(List<String> names, boolean reset) {
        if (reset) {
            for (var box : List.of(folder, type, modified, size)) box.getSelectionModel().selectFirst();
        }
        if (folder.getItems().subList(1, folder.getItems().size()).equals(names)) return;
        String previous = location();
        folder.getItems().setAll("全部位置");
        folder.getItems().addAll(names);
        folder.getSelectionModel().select(names.indexOf(previous) + 1);
    }

    void attach(StackPane page, Region bar, Runnable onChange) {
        var menu = new Flyout(page, trigger, Pos.TOP_RIGHT);
        trigger.getStyleClass().add("filter-button");
        trigger.setAccessibleText("文件筛选");
        bar.boundsInParentProperty().addListener((o, old, bounds) -> StackPane.setMargin(menu,
                new Insets(bounds.getMaxY() + 10, Math.max(0, page.getWidth() - bounds.getMaxX()), 0, 0)));
        var title = new Label("筛选文件");
        title.getStyleClass().add("panel-title");
        var reset = new Button("重置所有筛选条件");
        reset.getStyleClass().add("reset");
        reset.setMaxWidth(Double.MAX_VALUE);
        var options = List.of(folder, type, modified, size);
        reset.setOnAction(event -> options.forEach(box -> box.getSelectionModel().selectFirst()));
        menu.getChildren().addAll(title, row("文件位置", folder), row("文件类型", type),
                row("修改时间", modified), row("文件大小", size), reset);
        for (var box : options) {
            box.valueProperty().addListener((o, old, value) -> {
                if (box == type) suggestedType = false;
                if (box == modified) suggestedDays = false;
                long count = options.stream().filter(option -> index(option) > 0).count();
                trigger.setText(count == 0 ? "筛选" : "筛选 " + count);
                trigger.pseudoClassStateChanged(PseudoClass.getPseudoClass("active"), count > 0);
                onChange.run();
            });
        }
    }

    String location() {
        return index(folder) <= 0 ? "" : folder.getValue();
    }

    void clearSuggested() {
        if (suggestedType) type.getSelectionModel().selectFirst();
        if (suggestedDays) modified.getSelectionModel().selectFirst();
    }

    void apply(String extension, int days) {
        if (!extension.isEmpty()) {
            String label = extension.toUpperCase(java.util.Locale.ROOT);
            if (!type.getItems().contains(label)) type.getItems().add(label);
            type.getSelectionModel().select(label);
            suggestedType = true;
        }
        if (days > 0) {
            String label = days == 1 ? "今天" : "近 " + days + " 天";
            if (!modified.getItems().contains(label)) modified.getItems().add(label);
            modified.getSelectionModel().select(label);
            suggestedDays = true;
        }
    }

    SearchFilter filter() {
        int days = switch (index(modified)) {
            case 1 -> 1;
            case 2 -> 7;
            case 3 -> 14;
            default -> index(modified) > 3 ? Integer.parseInt(modified.getValue().split(" ")[1]) : 0;
        };
        return range(index(type) == 0 ? "" : type.getValue(), days, index(size));
    }

    static SearchFilter range(String extension, int days, int sizeIndex) {
        ZoneId zone = ZoneId.systemDefault();
        var today = LocalDate.now(zone);
        return new SearchFilter(extension.isEmpty() ? Set.of() : Set.of(extension),
                sizeIndex == 2 ? MIB : 0, sizeIndex == 1 ? MIB - 1 : Long.MAX_VALUE,
                days == 0 ? null : today.minusDays(days - 1).atStartOfDay(zone).toInstant(),
                days == 0 ? null : today.plusDays(1).atStartOfDay(zone).toInstant());
    }

    private static ComboBox<String> options(String... values) {
        var box = new ComboBox<String>();
        box.getItems().setAll(values);
        box.getSelectionModel().selectFirst();
        return box;
    }

    private static int index(ComboBox<String> box) {
        return box.getSelectionModel().getSelectedIndex();
    }

    private static HBox row(String title, ComboBox<String> box) {
        var label = new Label(title);
        box.setAccessibleText(title);
        label.setPrefWidth(86);
        box.setPrefWidth(144);
        var row = new HBox(label, box);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }
}
