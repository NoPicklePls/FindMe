package org.findme.search;

import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.storage.ScanRepository;
import org.findme.storage.ScanRepository.Snapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

/** 从已授权来源的最近一次文件记录中检索，不重新遍历目录。 */
public final class SearchService {
    private static final Comparator<FileMetadata> ORDER =
            Comparator.comparing(FileMetadata::lastModifiedTime).reversed()
                    .thenComparing(FileMetadata::path);
    private final ScanRepository repository;
    private final Set<Long> allowedSources;

    public SearchService(ScanRepository repository) {
        this.repository = repository;
        allowedSources = null;
    }

    /** 桌面端先排除离线、暂停和未选中的来源。空集合表示本轮没有可查的来源。 */
    public SearchService(ScanRepository repository, Set<Long> allowedSources) {
        this.repository = repository;
        this.allowedSources = Set.copyOf(allowedSources);
    }

    public List<FileMetadata> byName(String query) throws SQLException {
        return byName(query, SearchFilter.ALL);
    }

    public List<FileMetadata> byName(String query, SearchFilter filter) throws SQLException {
        var matchesFile = fileFilter(query, filter);
        var versions = repository.versions();
        var matches = new HashMap<Long, List<FileMetadata>>();
        for (long id : versions.keySet()) {
            if (allowedSources != null && !allowedSources.contains(id)) continue;
            matches.put(id, repository.files(id).stream().filter(matchesFile).toList());
        }
        return currentResults(versions, matches, ORDER);
    }

    // 查询后面的来源期间，先查完的来源也可能被撤销或重新扫描。
    <T> List<T> currentResults(Map<Long, String> versions, Map<Long, List<T>> results, Comparator<T> order)
            throws SQLException {
        var current = repository.versions();
        return versions.entrySet().stream()
                .filter(entry -> entry.getValue().equals(current.get(entry.getKey())))
                .flatMap(entry -> results.getOrDefault(entry.getKey(), List.of()).stream())
                .sorted(order).toList();
    }

    private Predicate<FileMetadata> fileFilter(String query, SearchFilter filter) {
        var terms = Keywords.split(query).stream().map(Keywords::literal).toList();
        return file -> filter.matches(file) && terms.stream()
                .allMatch(term -> term.matcher(file.fileName()).find());
    }

    private void requireSelected(long id) {
        if (allowedSources != null && !allowedSources.contains(id)) {
            throw new IllegalArgumentException("来源未选中");
        }
    }

    /** 旧版只有存储路径，不能按路径删段落。首次升级时调用方需要提供全部文件。 */
    public boolean reusable(Snapshot snapshot) throws IOException {
        requireSelected(snapshot.id());
        return IndexSeed.reusable(snapshot);
    }

    /** 仅写入未发布的新目录。previous 为空时完整建库，否则只解析 changed 中的文件。 */
    public IndexReport prepareUpdate(Snapshot next, Snapshot previous, ScanSource source,
                                     List<FileMetadata> changed, Set<Path> removed) throws IOException, SQLException {
        requireSelected(next.id());
        if (!next.pendingFor(repository)) {
            throw new IllegalArgumentException("需要本库尚未发布的新版本");
        }
        ParagraphIndex.requireCurrent(next);
        if (!source.equals(repository.sources().get(next.id()))) {
            throw new CancellationException("来源授权已变更");
        }
        if (previous != null && (previous.id() != next.id()
                || next.previous().filter(old -> old.directory().equals(previous.directory())).isEmpty())) {
            throw new IllegalArgumentException("旧索引与待更新的版本不符");
        }
        var report = ParagraphIndex.prepare(next, previous, source, changed, removed);
        ParagraphIndex.requireCurrent(next);
        return report;
    }

    /** 只为已完成扫描的来源建立正文索引，调用方可以独立决定何时重建。 */
    public IndexReport rebuild(long id) throws IOException, SQLException {
        requireSelected(id);
        var snapshot = repository.snapshot(id)
                .orElseThrow(() -> new IllegalArgumentException("来源未扫描或授权已失效"));
        try {
            var source = repository.sources().get(id);
            if (source == null) {
                throw new CancellationException("来源授权已失效");
            }
            var report = ParagraphIndex.rebuild(snapshot, source, repository.files(id));
            ParagraphIndex.requireCurrent(snapshot);
            return report;
        } finally {
            snapshot.cleanupIfObsolete();
        }
    }

    public List<ParagraphHit> byContent(String query) throws IOException, SQLException {
        return byContent(query, "", SearchFilter.ALL);
    }

    /** 在同一段内匹配所有正文词，可同时限定文件名和属性。 */
    public List<ParagraphHit> byContent(String query, String name, SearchFilter filter)
            throws IOException, SQLException {
        if (query.codePointCount(0, query.length()) > 256) {
            throw new IllegalArgumentException("正文查询最多 256 个字符");
        }
        var terms = Keywords.split(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        var body = ParagraphIndex.query(terms);
        var matchesFile = fileFilter(name, filter);
        var versions = repository.versions();
        var hits = new HashMap<Long, List<ParagraphHit>>();
        for (var entry : repository.sources().entrySet()) {
            long id = entry.getKey();
            if (allowedSources != null && !allowedSources.contains(id)) continue;
            var source = entry.getValue();
            var snapshot = repository.snapshot(id);
            if (snapshot.isEmpty()) {
                continue;
            }
            var version = snapshot.get();
            var candidates = new HashMap<String, FileMetadata>();
            for (var file : repository.files(id)) {
                if (matchesFile.test(file) && ContentReader.canRead(source, file)) {
                    candidates.put(file.path().toString(), file);
                }
            }
            try {
                hits.put(id, ParagraphIndex.find(version, source, candidates, body, query));
            } catch (IOException e) {
                // 撤销或重新扫描可能在查询中途清理旧目录。
                if (version.isCurrent()) {
                    throw e;
                }
            } finally {
                version.cleanupIfObsolete();
            }
        }
        return currentResults(versions, hits, Comparator.comparing(ParagraphHit::file, ORDER)
                .thenComparingInt(ParagraphHit::number));
    }
}
