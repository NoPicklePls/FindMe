package org.findme.search;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.storage.ScanRepository;
import org.findme.storage.ScanRepository.Snapshot;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 从已授权来源的最近一次文件记录中检索，不重新遍历目录。 */
public final class SearchService {
    private static final Comparator<FileMetadata> ORDER =
            Comparator.comparing(FileMetadata::lastModifiedTime).reversed()
                    .thenComparing(FileMetadata::path);
    private final ScanRepository repository;
    private final Set<Long> allowedSources;
    private final BooleanSupplier cancelled;

    public SearchService(ScanRepository repository) {
        this.repository = repository;
        allowedSources = null;
        cancelled = () -> false;
    }

    /** 桌面端先排除离线、暂停和未选中的来源。空集合表示本轮没有可查的来源。 */
    public SearchService(ScanRepository repository, Set<Long> allowedSources) {
        this(repository, allowedSources, () -> false);
    }

    public SearchService(ScanRepository repository, Set<Long> allowedSources, BooleanSupplier cancelled) {
        this.repository = repository;
        this.allowedSources = Set.copyOf(allowedSources);
        this.cancelled = cancelled;
    }

    private void checkCancelled() {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
            throw new CancellationException("查询已取消");
        }
    }

    public List<FileMetadata> byName(String query) throws SQLException {
        return byName(query, SearchFilter.ALL);
    }

    public List<FileMetadata> byName(String query, SearchFilter filter) throws SQLException {
        checkCancelled();
        var matchesName = nameFilter(query);
        var versions = repository.versions();
        var matches = new HashMap<Long, List<FileMetadata>>();
        for (long id : versions.keySet()) {
            if (allowedSources != null && !allowedSources.contains(id)) continue;
            checkCancelled();
            var files = repository.files(id, matchesName, cancelled);
            matches.put(id, filter.equals(SearchFilter.ALL) ? files : files.stream().filter(filter::matches).toList());
        }
        return currentResults(versions, matches, ORDER);
    }

    // 查询后面的来源期间，先查完的来源也可能被撤销或重新扫描。
    <T> List<T> currentResults(Map<Long, String> versions, Map<Long, List<T>> results, Comparator<T> order)
            throws SQLException {
        checkCancelled();
        var current = repository.versions();
        return versions.entrySet().stream()
                .filter(entry -> entry.getValue().equals(current.get(entry.getKey())))
                .flatMap(entry -> results.getOrDefault(entry.getKey(), List.of()).stream())
                .sorted(order).toList();
    }

    private Predicate<String> nameFilter(String query) {
        // 匹配器只在一次查询的当前线程内复用，避免每个文件再分配一组匹配器。
        var terms = Keywords.split(query).stream().map(term -> Keywords.literal(term).matcher("")).toList();
        if (terms.isEmpty()) return name -> true;
        return name -> {
            for (var term : terms) {
                if (!term.reset(name).find()) return false;
            }
            return true;
        };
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
        return matchingFiles(query, name, filter, false).stream()
                .flatMap(match -> match.hits().stream()).toList();
    }

    public record FileMatch(FileMetadata file, List<ParagraphHit> hits) {
        public FileMatch {
            hits = List.copyOf(hits);
        }
    }

    /** 桌面端的正文与全部范围。每个来源只读取一次文件记录，按文件汇总段落后排序。 */
    public List<FileMatch> matchingFiles(String query, SearchFilter filter, boolean includeNames)
            throws IOException, SQLException {
        return matchingFiles(query, "", filter, includeNames);
    }

    /** 组合查询要求文件名和正文同时满足，保留命中段落。 */
    public List<FileMatch> matchingContent(String query, String requiredName, SearchFilter filter)
            throws IOException, SQLException {
        return matchingFiles(query, requiredName, filter, false);
    }

    private List<FileMatch> matchingFiles(String query, String requiredName, SearchFilter filter, boolean includeNames)
            throws IOException, SQLException {
        return matchingFiles(query, requiredName, filter, includeNames, List.of());
    }

    /** 一次 Lucene 查询取任意线索命中的段落，沿用正文授权和版本复核。 */
    public List<FileMatch> anyContent(List<String> terms, SearchFilter filter) throws IOException, SQLException {
        if (terms.isEmpty()) return List.of();
        return matchingFiles(String.join(" ", terms), "", filter, false, terms);
    }

    private List<FileMatch> matchingFiles(String query, String requiredName, SearchFilter filter, boolean includeNames,
                                         List<String> alternatives) throws IOException, SQLException {
        checkCancelled();
        if (query.codePointCount(0, query.length()) > (alternatives.isEmpty() ? 256 : 512)) {
            throw new IllegalArgumentException("正文查询最多 256 个字符");
        }
        var terms = Keywords.split(query);
        if (terms.isEmpty()) {
            return includeNames ? byName(query, filter).stream().map(file -> new FileMatch(file, List.of())).toList()
                    : List.of();
        }
        var body = alternatives.isEmpty() ? ParagraphIndex.query(terms) : ParagraphIndex.any(alternatives);
        var required = nameFilter(requiredName);
        var matchesName = nameFilter(query);
        var versions = repository.versions();
        var matches = new HashMap<Long, List<FileMatch>>();
        for (var entry : repository.sources().entrySet()) {
            long id = entry.getKey();
            if (allowedSources != null && !allowedSources.contains(id)) continue;
            checkCancelled();
            var source = entry.getValue();
            boolean content = source.level() == AccessLevel.CONTENT
                    || source.directoryLevels().containsValue(AccessLevel.CONTENT);
            if (!content && !includeNames) continue;

            // 仅授权文件信息的来源只需还原文件名命中项。授权正文时还需保留仅正文命中的文件。
            var files = repository.files(id, content ? required : matchesName, cancelled);
            var names = new ArrayList<FileMetadata>();
            var candidates = new HashMap<String, FileMetadata>();
            for (var file : files) {
                checkCancelled();
                if (!filter.matches(file)) continue;
                if (includeNames && (!content || matchesName.test(file.fileName()))) names.add(file);
                if (content && ContentReader.canRead(source, file)) {
                    candidates.put(file.path().toString(), file);
                }
            }
            var hits = new HashMap<FileMetadata, List<ParagraphHit>>();
            if (!candidates.isEmpty()) {
                checkCancelled();
                for (var hit : paragraphs(id, source, candidates, body, query)) {
                    checkCancelled();
                    hits.computeIfAbsent(hit.file(), key -> new ArrayList<>()).add(hit);
                }
            }
            var rows = new ArrayList<FileMatch>();
            for (var file : names) {
                if (!hits.containsKey(file)) rows.add(new FileMatch(file, List.of()));
            }
            hits.forEach((file, paragraphs) -> {
                paragraphs.sort(Comparator.comparingInt(ParagraphHit::number));
                rows.add(new FileMatch(file, paragraphs));
            });
            matches.put(id, rows);
        }
        return currentResults(versions, matches, Comparator.comparing(FileMatch::file, ORDER));
    }

    private List<ParagraphHit> paragraphs(long id, ScanSource source, Map<String, FileMetadata> candidates,
                                          org.apache.lucene.search.Query body, String query)
            throws SQLException, IOException {
        var snapshot = repository.snapshot(id);
        if (snapshot.isEmpty()) return List.of();
        var version = snapshot.get();
        try {
            return ParagraphIndex.find(version, source, candidates, body, query, cancelled);
        } catch (IOException e) {
            // 撤销或重新扫描可能在查询中途清理旧目录。
            if (version.isCurrent()) throw e;
            return List.of();
        } finally {
            version.cleanupIfObsolete();
        }
    }
}
