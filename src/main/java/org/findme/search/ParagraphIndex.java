package org.findme.search;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.ngram.NGramTokenizer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.store.NIOFSDirectory;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.model.ScanResult;
import org.findme.storage.ScanRepository.Snapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** 一个扫描版本对应一个 Lucene 目录，一个非空段落对应一条文档。 */
final class ParagraphIndex {
    private ParagraphIndex() {
    }

    // 以单个 Unicode 字符为单位记录位置，使中文、英文子串和标点都可以按字面检索。
    private static class CharacterAnalyzer extends Analyzer {
        @Override
        protected TokenStreamComponents createComponents(String fieldName) {
            var tokenizer = new NGramTokenizer(1, 1);
            return new TokenStreamComponents(tokenizer, new LowerCaseFilter(tokenizer));
        }
    }

    static IndexReport rebuild(Snapshot snapshot, ScanSource source, List<FileMetadata> files)
            throws IOException, SQLException {
        requireCurrent(snapshot);
        Files.createDirectories(snapshot.directory());
        snapshot.checkDirectory();
        return write(snapshot, source, files, Set.of(), false);
    }

    static IndexReport prepare(Snapshot next, Snapshot previous, ScanSource source,
                               List<FileMetadata> changed, Set<Path> removed) throws IOException, SQLException {
        Files.createDirectory(next.directory());
        next.checkDirectory();
        if (previous != null) {
            try {
                IndexSeed.copy(previous, next.directory());
            } finally {
                previous.cleanupIfObsolete();
            }
            requireCurrent(next);
        }
        return write(next, source, changed, removed, previous != null);
    }

    // Windows 的路径比较忽略大小写，另存原始路径供结果展示。
    private static String pathKey(Path path) {
        String text = path.toString();
        if (!path.getFileSystem().getSeparator().equals("\\")) return text;
        char[] chars = text.toCharArray();
        for (int i = 0; i < chars.length; i++) chars[i] = Character.toUpperCase(chars[i]);
        return new String(chars);
    }

    private static IndexReport write(Snapshot snapshot, ScanSource source, List<FileMetadata> files,
                                     Set<Path> removed, boolean append) throws IOException, SQLException {
        var mode = append ? IndexWriterConfig.OpenMode.APPEND : IndexWriterConfig.OpenMode.CREATE;
        try (var directory = new NIOFSDirectory(snapshot.directory());
             var analyzer = new CharacterAnalyzer();
             var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer)
                     .setOpenMode(mode).setCommitOnClose(false))) {
            if (append) {
                // 即使新文件解析失败，也必须移除它上次的命中段落。
                for (Path path : removed) writer.deleteDocuments(new Term("file", pathKey(path)));
                for (var file : files) writer.deleteDocuments(new Term("file", pathKey(file.path())));
            }
            int indexed = 0, paragraphs = 0, skipped = 0;
            var failures = new ArrayList<ScanResult.Failure>();
            for (FileMetadata file : files) {
                if (!ContentReader.canRead(source, file)) {
                    skipped++;
                    continue;
                }
                requireCurrent(snapshot);
                List<String> lines;
                try {
                    lines = ContentReader.read(source, file);
                } catch (IOException | SecurityException e) {
                    failures.add(new ScanResult.Failure(file.path(), e.getMessage()));
                    continue;
                }
                if (lines.isEmpty()) {
                    skipped++;
                    continue;
                }
                String key = pathKey(file.path());
                for (int i = 0; i < lines.size(); i++) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new CancellationException("索引任务已取消");
                    }
                    var doc = new Document();
                    doc.add(new StringField("file", key, Field.Store.NO));
                    doc.add(new StoredField("path", file.path().toString()));
                    doc.add(new StoredField("number", i + 1));
                    doc.add(new TextField("body", lines.get(i), Field.Store.YES));
                    writer.addDocument(doc);
                }
                indexed++;
                paragraphs += lines.size();
            }
            // 只提交完整的一轮。索引写入失败时，close 放弃本次修改。
            requireCurrent(snapshot);
            writer.setLiveCommitData(IndexSeed.FORMAT.entrySet());
            writer.commit();
            return new IndexReport(indexed, paragraphs, skipped, failures);
        }
    }

    static void requireCurrent(Snapshot snapshot) throws SQLException {
        if (Thread.currentThread().isInterrupted() || !snapshot.isCurrent()) {
            throw new CancellationException("索引任务已取消或扫描版本已变更");
        }
    }

    static Query any(List<String> terms) {
        var any = new BooleanQuery.Builder();
        for (String term : terms) any.add(query(List.of(term)), BooleanClause.Occur.SHOULD);
        return any.build();
    }

    static Query query(List<String> terms) {
        var all = new BooleanQuery.Builder();
        for (String term : terms) {
            var phrase = new PhraseQuery.Builder();
            term.codePoints().map(Character::toLowerCase)
                    .forEach(ch -> phrase.add(new Term("body", Character.toString(ch))));
            all.add(phrase.build(), BooleanClause.Occur.MUST);
        }
        return all.build();
    }

    static List<ParagraphHit> find(Snapshot snapshot, ScanSource source, Map<String, FileMetadata> candidates,
                                   Query query, String keywords, BooleanSupplier cancelled) throws IOException {
        if (candidates.isEmpty() || Files.notExists(snapshot.directory())) {
            return List.of();
        }
        snapshot.checkDirectory();
        var hits = new ArrayList<ParagraphHit>();
        var checked = new HashSet<String>();
        try (var directory = new NIOFSDirectory(snapshot.directory())) {
            if (!DirectoryReader.indexExists(directory)) {
                return List.of();
            }
            try (var reader = DirectoryReader.open(directory)) {
                var searcher = new IndexSearcher(reader);
                var fields = searcher.storedFields();
                ScoreDoc after = null;
                while (true) {
                    if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
                        throw new CancellationException("查询已取消");
                    }
                    var page = searcher.searchAfter(after, query, 128).scoreDocs;
                    if (page.length == 0) {
                        break;
                    }
                    for (ScoreDoc score : page) {
                        Document doc = fields.document(score.doc);
                        String path = doc.get("path");
                        var file = candidates.get(path);
                        if (file == null) {
                            continue;
                        }
                        // 每个命中文件只检查一次属性。变更、删除或无法访问时隐藏该文件的所有段落。
                        if (checked.add(path)) {
                            if (cancelled.getAsBoolean()) throw new CancellationException("查询已取消");
                            try {
                                ContentReader.checkUnchanged(source, file);
                            } catch (IOException | SecurityException e) {
                                candidates.remove(path);
                                continue;
                            }
                        }
                        int number = doc.getField("number").numericValue().intValue();
                        hits.add(new ParagraphHit(file, number, doc.get("body"), keywords));
                    }
                    after = page[page.length - 1];
                }
            }
        }
        return hits;
    }
}
