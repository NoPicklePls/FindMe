package org.findme.desktop;

import org.findme.model.FileMetadata;
import org.findme.search.ParagraphHit;
import org.findme.search.SearchFilter;
import org.findme.search.SearchService;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 两种库都按完整文件路径聚合命中段落。查询只使用当前库的仓库和授权。 */
final class LibrarySearch {
    enum Scope { CONTENT, NAME, ALL }

    record Result(FileMetadata file, String folder, List<ParagraphHit> hits) {
        Result {
            hits = List.copyOf(hits);
        }
    }

    private LibrarySearch() {}

    static List<Result> personal(LocalLibrary library, String text, Scope scope,
                                 SearchFilter filter, String location) throws SQLException, IOException {
        var sources = library.sources().stream()
                .filter(source -> !source.paused() && source.online())
                .filter(source -> location.isEmpty() || location.equals(source.name()))
                .toList();
        if (sources.isEmpty()) return List.of();

        var ids = sources.stream().map(LocalLibrary.Source::id).collect(Collectors.toSet());
        return query(new SearchService(library.repository(), ids), text, scope, filter, parent -> {
            for (var source : sources) {
                var root = source.config().root();
                if (parent.equals(root)) return source.name();
                if (parent.startsWith(root)) {
                    return source.name() + "/" + root.relativize(parent).toString().replace('\\', '/');
                }
            }
            return null;
        });
    }

    static List<Result> query(SearchService search, String text, Scope scope, SearchFilter filter,
                              Function<Path, String> folderLabel) throws IOException, SQLException {
        var grouped = new HashMap<FileMetadata, List<ParagraphHit>>();
        if (text.isBlank() || scope != Scope.CONTENT) {
            for (var file : search.byName(text, filter)) {
                grouped.put(file, new ArrayList<>());
            }
        }
        if (!text.isBlank() && scope != Scope.NAME) {
            for (var hit : search.byContent(text, "", filter)) {
                grouped.computeIfAbsent(hit.file(), key -> new ArrayList<>()).add(hit);
            }
        }
        var results = new ArrayList<Result>();
        grouped.forEach((file, hits) -> {
            String folder = folderLabel.apply(file.path().getParent());
            if (folder != null) results.add(new Result(file, folder, hits));
        });
        results.sort(Comparator.comparing((Result row) -> row.file().lastModifiedTime()).reversed()
                .thenComparing(row -> row.file().path()));
        return List.copyOf(results);
    }
}
