package org.findme.service;

import org.findme.model.FileMetadata;
import org.findme.search.ContentReader;
import org.findme.storage.ExportReview;
import org.findme.storage.FilingStore;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceCatalog.Item;
import org.findme.storage.WorkspaceCatalog.Tag;
import org.findme.storage.WorkspaceCatalog.View;
import org.findme.storage.WorkspaceCatalog;
import org.findme.storage.WorkspaceStore.Workspace;
import org.findme.storage.WorkspaceStore;
import org.findme.workspace.FileClassifier.Category;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

/** 全局标签按工作区关联汇总。同路径的不同归类保留各自的工作区名称。 */
public record WorkspaceData(List<Workspace> spaces, Workspace active, Map<Long, View> views,
                     List<ExportReview.Check> checks, FilingStore.Settings settings, List<FilingStore.Entry> history) {
    WorkspaceData(List<Workspace> spaces, Workspace active, Map<Long, View> views, List<ExportReview.Check> checks) {
        this(spaces, active, views, checks, new FilingStore.Settings("",true,true), List.of());
    }
    public static WorkspaceData load(ScanRepository repo, long selected, long globalTag, Set<Long> online) throws SQLException {
        var versions = repo.versions();
        var spaces = new WorkspaceStore(repo).list();
        var active = spaces.stream().filter(w -> w.id() == selected).findFirst()
                .orElse(spaces.isEmpty() ? null : spaces.getFirst());
        var views = new HashMap<Long, View>();
        var catalog = new WorkspaceCatalog(repo);
        for (var space : spaces) {
            if (globalTag != 0 || space.equals(active)) views.put(space.id(), catalog.view(space.id()));
        }
        var checks = active == null ? List.<ExportReview.Check>of() : new ExportReview(repo).check(active.id(), online);
        var filing = new FilingStore(repo);
        var result = active == null ? new WorkspaceData(spaces, null, Map.copyOf(views), checks)
                : new WorkspaceData(spaces, active, Map.copyOf(views), checks, filing.settings(active.id()),
                        filing.history(active.id(),views.get(active.id())));
        if (!versions.equals(repo.versions())) throw new CancellationException("索引已更新");
        return result;
    }

    public View view() { return views.get(active.id()); }

    public static String preview(ScanRepository library, FileMetadata file, String reason) throws SQLException {
        var versions = library.versions();
        for (var source : library.sources().entrySet()) {
            if (!file.path().startsWith(source.getValue().root()) || !library.isIndexed(source.getKey(), file)) continue;
            try {
                String sample = ContentReader.sample(source.getValue(), file);
                if (!sample.isBlank() && versions.equals(library.versions()) && library.isIndexed(source.getKey(), file)) {
                    return sample.substring(0, Math.min(sample.length(), 240));
                }
            } catch (java.io.IOException | RuntimeException ignored) {
                // 保留已授权的文件信息，单份文档解析失败不影响挑选。
            }
        }
        return reason.isBlank() ? "暂无可预览的授权正文" : reason;
    }

    public List<Item> recent() {
        return view().items().stream().sorted(Comparator.comparingLong(Item::openedAt).reversed()
                .thenComparing(i -> !i.starred())).limit(3).toList();
    }

    public List<Item> related(List<Item> recent, List<LibrarySearch.Result> recommendations) {
        var hits = recommendations.stream().filter(r -> !r.weak()).map(r -> r.file().path()).collect(Collectors.toSet());
        return view().items().stream().filter(i -> !recent.contains(i)).sorted(Comparator
                .comparing((Item i) -> !hits.contains(i.file().path()))
                .thenComparing(i -> !i.starred())
                .thenComparing(Comparator.comparingLong(Item::addedAt).reversed()))
                .limit(3).toList();
    }

    public static String title(View view, Category category) {
        if (category.parentId() == 0) return category.name();
        return view.categories().stream().filter(c -> c.id() == category.parentId()).findFirst()
                .map(parent -> parent.name() + " / " + category.name()).orElse(category.name());
    }

    public String location(Item item) {
        var view = views.get(item.workspaceId());
        return view.categories().stream().filter(c -> c.id() == item.categoryId()).findFirst()
                .map(c -> title(view, c)).orElse("未分类");
    }

    public List<Item> filter(long group, Tag tag, String text) {
        var result = new ArrayList<Item>();
        String term = text.strip().toLowerCase(Locale.ROOT);
        var included = view().categories().stream().filter(c -> group > 0 && c.parentId() == group)
                .map(Category::id).toList();
        for (var space : spaces) {
            if (!space.equals(active) && (tag == null || !tag.global())) continue;
            var available = views.get(space.id());
            if (available == null) continue; // 刚切换全局标签，其他工作区仍在后台加载。
            for (var item : available.items()) {
                if (group >= 0 && item.categoryId() != group && !included.contains(item.categoryId())) continue;
                if (tag != null && !item.tags().contains(tag.id())) continue;
                if (item.file().fileName().toLowerCase(Locale.ROOT).contains(term)) result.add(item);
            }
        }
        return List.copyOf(result);
    }
}
