package org.findme.service;

import org.findme.model.FileMetadata;
import org.findme.search.SearchService;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceCatalog.Item;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;

/** 一份工作区一份选择。列表只是投影，重建、翻页和筛选不改变已选项。 */
public final class WorkspaceSelection {
    public record Row(Path folder, List<FileMetadata> files) {}
    private final Map<Path, FileMetadata> chosen = new LinkedHashMap<>();
    private final Set<Path> members = new HashSet<>();

    public record Library(List<FileMetadata> files, List<Path> roots) {}

    public static Library load(ScanRepository repo, Set<Long> online) throws SQLException {
        var search = online == null ? new SearchService(repo) : new SearchService(repo, online);
        var files = search.byName("");
        return new Library(files, repo.sources().values().stream().map(source -> source.root()).toList());
    }

    public void members(List<Item> items) {
        members.clear();
        items.forEach(item -> members.add(item.file().path()));
        chosen.keySet().removeAll(members);
    }

    public boolean member(FileMetadata file) { return members.contains(file.path()); }
    public boolean selected(FileMetadata file) { return chosen.containsKey(file.path()); }
    public int size() { return chosen.size(); }
    public List<FileMetadata> files() { return List.copyOf(chosen.values()); }
    public void clear() { chosen.clear(); }

    public void select(Collection<FileMetadata> files, boolean on) {
        for (var file : files) {
            if (on && !member(file)) chosen.put(file.path(), file);
            else chosen.remove(file.path());
        }
    }

    public int reconcile(List<FileMetadata> library) {
        var available = new HashSet<>(library);
        int before = size();
        chosen.values().removeIf(file -> !available.contains(file));
        return before - size();
    }

    /** 文件夹由索引中获授权的文件反推，不遍历磁盘。选中父目录只包含当前匹配项。 */
    public static List<Row> rows(List<FileMetadata> files, String query, boolean folders, Path parent, List<Path> roots) {
        String[] terms = query.isBlank() ? new String[0] : query.strip().toLowerCase(Locale.ROOT).split("\\s+");
        var rows = new ArrayList<Row>();
        var groups = new TreeMap<Path, List<FileMetadata>>();
        nextFile: for (var file : files) {
            var path = file.path();
            if (parent != null && !path.startsWith(parent)) continue;
            if (terms.length > 0) {
                String label = path.toString().toLowerCase(Locale.ROOT);
                for (String term : terms) if (!label.contains(term)) continue nextFile;
            }
            Path folder = null;
            if (folders) {
                if (parent == null) folder = roots.stream().filter(path::startsWith).findFirst().orElse(null);
                else if (!parent.equals(path.getParent())) folder = parent.resolve(parent.relativize(path).getName(0));
            }
            if (folder == null) rows.add(new Row(null, List.of(file)));
            else groups.computeIfAbsent(folder, k -> new ArrayList<>()).add(file);
        }
        var all = new ArrayList<Row>();
        groups.forEach((path, group) -> all.add(new Row(path, List.copyOf(group))));
        all.addAll(rows);
        return List.copyOf(all);
    }
}
