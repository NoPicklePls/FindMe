package org.findme.service;

import org.findme.model.FileMetadata;
import org.findme.search.ParagraphHit;
import org.findme.search.SearchFilter;
import org.findme.search.SearchService;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 两种库都按完整文件路径聚合命中段落。查询只使用当前库的仓库和授权。 */
public final class LibrarySearch {
    public enum Scope { CONTENT, NAME, ALL }

    public record Result(FileMetadata file, String folder, List<ParagraphHit> hits, String reason, boolean weak) {
        public Result(FileMetadata file, String folder, List<ParagraphHit> hits, String reason) {
            this(file, folder, hits, reason, false);
        }
        public Result(FileMetadata file, String folder, List<ParagraphHit> hits) { this(file, folder, hits, ""); }
        public Result {
            hits = List.copyOf(hits);
        }
    }

    private LibrarySearch() {}

    static List<Result> personal(LocalLibrary library, String text, Scope scope,
                                 SearchFilter filter, String location) throws SQLException, IOException {
        return personal(library, text, scope, filter, location, () -> false);
    }

    static List<Result> personal(LocalLibrary library, String text, Scope scope, SearchFilter filter,
                                 String location, BooleanSupplier cancelled) throws SQLException, IOException {
        return personal(library, text, scope, filter, location, "", cancelled);
    }

    static List<Result> personal(LocalLibrary library, String text, Scope scope, SearchFilter filter,
                                 String location, String requiredName, BooleanSupplier cancelled) throws SQLException, IOException {
        if (cancelled.getAsBoolean()) throw new CancellationException("查询已取消");
        var sources = library.sources().stream()
                .filter(source -> !source.paused() && source.online())
                .filter(source -> location.isEmpty() || location.equals(source.name()))
                .toList();
        if (sources.isEmpty()) return List.of();

        var ids = sources.stream().map(LocalLibrary.Source::id).collect(Collectors.toSet());
        return query(new SearchService(library.repository(), ids, cancelled), text, scope, filter, parent -> {
            for (var source : sources) {
                var root = source.config().root();
                if (parent.equals(root)) return source.name();
                if (parent.startsWith(root)) {
                    return source.name() + "/" + root.relativize(parent).toString().replace('\\', '/');
                }
            }
            return null;
        }, requiredName, cancelled);
    }

    static List<Result> query(SearchService search, String text, Scope scope, SearchFilter filter,
                              Function<Path, String> folderLabel, String requiredName, BooleanSupplier cancelled)
            throws IOException, SQLException {
        // 服务层已经按修改时间与路径排好序。同一目录的显示名称每轮只计算一次。
        var folders = new HashMap<Path, String>();
        var results = new ArrayList<Result>();
        if (text.isBlank() || scope == Scope.NAME) {
            for (var file : search.byName(text, filter)) {
                if (cancelled.getAsBoolean()) throw new CancellationException("查询已取消");
                String folder = folders.computeIfAbsent(file.path().getParent(), folderLabel);
                if (folder != null) results.add(new Result(file, folder, List.of()));
            }
        } else {
            var matches = requiredName.isBlank() ? search.matchingFiles(text, filter, scope == Scope.ALL)
                    : search.matchingContent(text, requiredName, filter);
            for (var match : matches) {
                if (cancelled.getAsBoolean()) throw new CancellationException("查询已取消");
                String folder = folders.computeIfAbsent(match.file().path().getParent(), folderLabel);
                if (folder != null) results.add(new Result(match.file(), folder, match.hits()));
            }
        }
        return List.copyOf(results);
    }
}
