package org.findme.workspace;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.View;
import org.findme.workspace.FileClassifier.Category;

import java.nio.file.Path;
import java.util.*;

/** 预览和实际写入共用同一份清单。所有输出名都按单个 Windows 路径段处理。 */
public final class ExportPlan {
    public enum Layout { CATEGORY, TAG, FLAT }
    public record Copy(Item item, Path relative) {}
    private final List<Copy> copies = new ArrayList<>();
    private final List<String> skipped = new ArrayList<>();
    private final Set<String> used = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Path> folders = new HashMap<>();
    private final String name;

    public ExportPlan(String name, Layout layout, List<Item> selection, Map<Long, View> views,
                      Collection<ScanSource> sources) {
        this.name = safe(name);
        var categories = new HashMap<Long, Category>();
        for (var view : views.values()) {
            for (var c : view.categories()) categories.put(c.id(), c);
        }
        // 先保留所有目录名，避免同名文件挡住二级分类。
        var destinations = new LinkedHashMap<Item, List<Path>>();
        for (var item : selection) {
            var view = views.get(item.workspaceId());
            var file = item.file();
            if (sources.stream().noneMatch(s -> AccessPolicy.forFile(s, file.path()) == AccessLevel.CONTENT)) {
                skipped.add(file.path() + "　需授予正文读取权限");
                continue;
            }
            var paths = new ArrayList<Path>();
            switch (layout) {
                case FLAT -> paths.add(Path.of(""));
                case CATEGORY -> {
                    var c = categories.get(item.categoryId());
                    Path parent = Path.of("");
                    if (c != null && c.parentId() != 0) {
                        var root = categories.get(c.parentId());
                        parent = folder("c" + root.id(), parent, root.name());
                    }
                    paths.add(folder("c" + item.categoryId(), parent, c == null ? "未分类" : c.name()));
                }
                case TAG -> {
                    for (var tag : view.tags()) {
                        if (item.tags().contains(tag.id())) paths.add(folder("t" + tag.id(), Path.of(""), tag.name()));
                    }
                    if (paths.isEmpty()) paths.add(folder("none", Path.of(""), "无标签"));
                }
            }
            destinations.put(item, paths);
        }
        destinations.forEach((item, paths) -> {
            for (Path path : paths) copies.add(new Copy(item, reserve(path, safe(item.file().fileName()), true)));
        });
    }

    private Path folder(String key, Path parent, String label) {
        return folders.computeIfAbsent(key, ignored -> reserve(parent, safe(label), false));
    }

    private Path reserve(Path parent, String name, boolean file) {
        int dot = file ? name.lastIndexOf('.') : -1;
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        Path result = parent.resolve(name);
        for (int n = 1; !used.add(result.toString()); n++) {
            result = parent.resolve(base + " (" + n + ")" + ext);
        }
        return result;
    }

    private static String safe(String value) {
        String name = value.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip().replaceFirst("[. ]+$", "");
        if (name.isEmpty()) return "_";
        if (name.matches("(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³]) *(\\..*)?")) return "_" + name;
        return name;
    }

    public String name() { return name; }
    public List<Copy> copies() { return List.copyOf(copies); }
    public List<String> skipped() { return List.copyOf(skipped); }
    public long bytes() { return copies.stream().mapToLong(c -> c.item().file().sizeBytes()).sum(); }
}
