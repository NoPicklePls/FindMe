package org.findme.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.findme.model.FileMetadata;
import org.findme.scanner.ScanService;
import org.findme.search.SearchFilter;
import org.findme.search.SearchService;
import org.findme.storage.ScanRepository;
import org.findme.storage.WorkspaceStore;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 只查询本地个人库。参数不会触发新授权、扫描或云端请求。 */
final class LibraryCli {
    static final Set<String> COMMANDS = Set.of("search", "detail", "workspaces", "workspace");
    private static final ObjectMapper JSON = new ObjectMapper();
    record Result(int code, String json) {}

    static Result run(Path database, String... args) {
        try {
            if (args.length == 0 || !COMMANDS.contains(args[0])
                    || args.length != ("workspaces".equals(args[0]) ? 1 : 2)) return error(2, "usage");
            String value = args.length == 2 ? args[1] : "";
            if (args.length == 2 && value.isBlank()) return error(2, "usage");
            if ("search".equals(args[0]) && value.codePointCount(0, value.length()) > 256)
                return error(2, "query_too_long");
            if ("detail".equals(args[0]) && !Path.of(value).isAbsolute()) return error(2, "absolute_path_required");
            long space = "workspace".equals(args[0]) ? Long.parseLong(value) : 1;
            if (space <= 0) return error(2, "invalid_argument");
            if (!Files.isRegularFile(database)) return error(1, "library_unavailable");

            var repository = new ScanRepository(database);
            if (args[0].startsWith("workspace")) {
                var store = new WorkspaceStore(repository);
                var spaces = store.list();
                if ("workspaces".equals(args[0])) return ok(spaces);
                if (spaces.stream().noneMatch(w -> w.id() == space)) return error(1, "not_found");
                return ok(store.files(space).stream().map(LibraryCli::metadata).toList());
            }

            var online = new HashSet<Long>();
            for (var profile : repository.profiles()) {
                if (profile.paused()) continue;
                try {
                    ScanService.checkRoot(profile.config().root());
                    online.add(profile.id());
                } catch (IOException | SecurityException ignored) {
                    // 与桌面端一致，跳过离线目录。
                }
            }
            var search = new SearchService(repository, online);
            if ("detail".equals(args[0])) {
                // 只按索引中已有的路径匹配，不对用户传入的任意路径读取属性。
                Path path = Path.of(value).normalize();
                if (path.getFileName() == null) return error(1, "not_found");
                for (var file : search.byName(path.getFileName().toString())) {
                    if (file.path().equals(path)) return ok(metadata(file));
                }
                return error(1, "not_found");
            }
            var matches = search.matchingFiles(value, SearchFilter.ALL, true);
            return ok(matches.stream().map(match -> Map.of("file", metadata(match.file()),
                    "match", match.hits().isEmpty() ? "name" : "content",
                    "paragraphs", match.hits().size())).toList());
        } catch (IllegalArgumentException e) {
            return error(2, "invalid_argument");
        } catch (SQLException | IOException | RuntimeException e) {
            LoggerFactory.getLogger(LibraryCli.class).error("查询文件库失败，异常类型 {}", e.getClass().getName());
            return error(1, "query_failed");
        }
    }

    private static Map<String, Object> metadata(FileMetadata file) {
        return Map.of("path", file.path().toString(), "name", file.fileName(), "extension", file.extension(),
                "sizeBytes", file.sizeBytes(), "created", file.creationTime().toString(),
                "modified", file.lastModifiedTime().toString());
    }

    private static Result ok(Object data) throws IOException {
        return new Result(0, JSON.writeValueAsString(Map.of("status", "ok", "data", data)));
    }

    private static Result error(int code, String reason) {
        return new Result(code, "{\"error\":\"" + reason + "\"}");
    }
}
