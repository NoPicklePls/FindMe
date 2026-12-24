package org.findme.search;

import org.findme.model.FileMetadata;
import org.findme.storage.ScanRepository;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 从已授权来源的最近一次文件记录中检索，不重新遍历目录。 */
public final class SearchService {
    private static final Comparator<FileMetadata> ORDER =
            Comparator.comparing(FileMetadata::lastModifiedTime).reversed()
                    .thenComparing(FileMetadata::path);
    private final ScanRepository repository;

    public SearchService(ScanRepository repository) {
        this.repository = repository;
    }

    public List<FileMetadata> byName(String query) throws SQLException {
        return byName(query, SearchFilter.ALL);
    }

    public List<FileMetadata> byName(String query, SearchFilter filter) throws SQLException {
        var terms = Keywords.split(query).stream().map(Keywords::literal).toList();
        List<FileMetadata> matches = new ArrayList<>();
        for (long id : repository.sources().keySet()) {
            for (FileMetadata file : repository.files(id)) {
                if (filter.matches(file) && terms.stream().allMatch(term -> term.matcher(file.fileName()).find())) {
                    matches.add(file);
                }
            }
        }
        return matches.stream().sorted(ORDER).toList();
    }
}
