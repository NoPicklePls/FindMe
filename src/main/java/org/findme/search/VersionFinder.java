package org.findme.search;

import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.search.DuplicateFinder.Failure;
import org.findme.storage.ScanRepository;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 只用选中文档与当前结果逐一比较。分数表示正文相似程度，不推断版本先后关系。 */
public final class VersionFinder {
    public record Match(FileMetadata file, int score) {}
    public record Report(List<Match> matches, int compared, int copies, List<Failure> failures) {
        public Report {
            matches = List.copyOf(matches);
            failures = List.copyOf(failures);
        }
    }

    private final ScanRepository repository;
    private final BooleanSupplier cancelled;

    public VersionFinder(ScanRepository repository, BooleanSupplier cancelled) {
        this.repository = repository;
        this.cancelled = cancelled;
    }

    public Report find(FileMetadata reference, List<FileMetadata> files) throws SQLException, IOException {
        var scope = new ComparisonScope(repository, cancelled);
        var failures = new ArrayList<Failure>();
        var documents = files.stream().filter(file -> DocumentExtractor.supports(file.extension())).toList();
        var candidates = scope.candidates(documents, failures);
        ScanSource source = candidates.get(reference);
        if (source == null) {
            throw new IllegalArgumentException("请在结果中选择一份已授权正文、索引有效的 TXT、PDF 或 DOCX");
        }
        scope.requireCurrent();
        var similarity = new VersionSimilarity(ContentReader.read(source, reference));
        if (!similarity.sufficient()) {
            throw new IllegalArgumentException("选中文档的文字太少或重复过多，请换一份文档");
        }

        int compared = 0, copies = 0;
        var matches = new ArrayList<Match>();
        for (var entry : candidates.entrySet()) {
            var file = entry.getKey();
            if (reference.path().equals(file.path())) continue;
            scope.requireCurrent();
            try {
                var paragraphs = ContentReader.read(entry.getValue(), file);
                int score = similarity.score(paragraphs);
                // 正文相同也可能是不同格式或排版。只有字节相同才排除为精确副本。
                if (score == 100 && file.sizeBytes() == reference.sizeBytes()) {
                    scope.requireCurrent();
                    ContentReader.checkUnchanged(source, reference);
                    ContentReader.checkUnchanged(entry.getValue(), file);
                    boolean identical = DuplicateFinder.sameBytes(reference, file, cancelled);
                    ContentReader.checkUnchanged(entry.getValue(), file);
                    if (identical) {
                        copies++;
                        continue;
                    }
                }
                compared++;
                if (score >= VersionSimilarity.THRESHOLD) matches.add(new Match(file, score));
            } catch (IOException | SecurityException e) {
                failures.add(new Failure(file, e instanceof IOException && e.getMessage() != null
                        ? e.getMessage() : "没有读取权限"));
            }
        }
        // 解析较慢的文档时，前面已经命中的文件可能已被更改或删除。
        scope.requireCurrent();
        matches.removeIf(match -> {
            ComparisonScope.checkCancelled(cancelled);
            try {
                ContentReader.checkUnchanged(candidates.get(match.file()), match.file());
                return false;
            } catch (IOException | SecurityException e) {
                failures.add(new Failure(match.file(), "文件已变更或无法访问，请刷新后重试"));
                return true;
            }
        });
        matches.sort(Comparator.comparingInt(Match::score).reversed()
                .thenComparing(m -> m.file().lastModifiedTime(), Comparator.reverseOrder())
                .thenComparing(m -> m.file().path()));
        scope.requireCurrent();
        ContentReader.checkUnchanged(source, reference);
        scope.requireCurrent();
        return new Report(matches, compared, copies, failures);
    }
}
