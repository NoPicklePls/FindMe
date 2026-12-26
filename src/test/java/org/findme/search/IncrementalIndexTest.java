package org.findme.search;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.NIOFSDirectory;
import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.scanner.DirectoryScanner;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.ScanRepository;
import org.findme.storage.ScanRepository.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class IncrementalIndexTest {
    @TempDir Path temp;
    private ScanSource source;
    private ScanRepository repository;
    private SearchService search;
    private long id;
    private Path note;

    @BeforeEach
    void prepare() throws Exception {
        Path root = Files.createDirectory(temp.resolve("文档"));
        source = new ScanSource(root, AccessLevel.CONTENT, Map.of(Path.of("私密"), AccessLevel.METADATA),
                Set.of(), true);
        note = Files.writeString(root.resolve("笔记.txt"), "旧词\n第二段");
        repository = new ScanRepository(temp.resolve("index.db"));
        search = new SearchService(repository);
        id = repository.saveSource(source);
    }

    private Snapshot build() throws Exception {
        var next = repository.prepareSnapshot(id);
        var files = DirectoryScanner.scan(source).files();
        search.prepareUpdate(next, null, source, files, Set.of());
        assertTrue(repository.publish(next, files, Set.of()));
        assertTrue(search.reusable(next));
        return next;
    }

    private int paragraphs(Snapshot snapshot) throws IOException {
        try (var dir = new NIOFSDirectory(snapshot.directory()); var reader = DirectoryReader.open(dir)) {
            return reader.numDocs();
        }
    }

    @Test
    void copiesUnchangedParagraphsAndOnlyPublishesTheNewCommitWithItsFileList() throws Exception {
        Files.writeString(source.root().resolve("保留.txt"), "保留的段落");
        Path oldName = Files.writeString(source.root().resolve("移除.txt"), "待移除");
        var previous = build();
        var next = repository.prepareSnapshot(id);
        Files.writeString(note, "新词");
        var added = Files.writeString(source.root().resolve("新增.txt"), "新增段落");
        var changed = List.of(FileMetadataReader.read(source, note), FileMetadataReader.read(source, added));
        var report = search.prepareUpdate(next, previous, source, changed, Set.of(oldName));
        assertEquals(new IndexReport(2, 2, 0, List.of()), report);
        assertEquals(4, paragraphs(previous));
        assertEquals(3, paragraphs(next));
        assertEquals(1, search.byContent("待移除").size());
        assertTrue(search.byContent("新词").isEmpty());

        assertTrue(repository.publish(next, changed, Set.of(oldName)));
        assertFalse(Files.exists(previous.directory()));
        assertEquals(1, search.byContent("保留").size());
        assertEquals(1, search.byContent("新增段落").size());
        assertEquals(1, search.byContent("新词").size());
        assertTrue(search.byContent("旧词").isEmpty());
        assertTrue(search.byContent("待移除").isEmpty());

        var delete = repository.prepareSnapshot(id);
        assertEquals(0, search.prepareUpdate(delete, next, source, List.of(), Set.of(note)).indexed());
        assertTrue(repository.publish(delete, List.of(), Set.of(note)));
        assertEquals(2, paragraphs(delete));
        assertEquals(1, search.byContent("保留").size());
    }

    @Test
    void failedReplacementDropsOldParagraphsButKeepsTheFileName() throws Exception {
        var previous = build();
        Files.write(note, new byte[]{(byte) 0xef, (byte) 0xbb, (byte) 0xbf, (byte) 0xff});
        var changed = List.of(FileMetadataReader.read(source, note));
        var next = repository.prepareSnapshot(id);
        var report = search.prepareUpdate(next, previous, source, changed, Set.of());
        assertEquals(1, report.failures().size());
        assertTrue(repository.publish(next, changed, Set.of()));
        assertEquals(0, paragraphs(next));
        assertEquals(1, search.byName("笔记").size());
        assertTrue(search.byContent("旧词").isEmpty());
    }

    @Test
    void legacyMissingAndUnreadableCommitsNeedFullRebuild() throws Exception {
        repository.replaceFiles(id, DirectoryScanner.scan(source).files());
        var legacy = repository.snapshot(id).orElseThrow();
        assertFalse(search.reusable(legacy));
        try (var dir = new NIOFSDirectory(legacy.directory());
             var writer = new IndexWriter(dir, new IndexWriterConfig())) {
            var doc = new Document();
            doc.add(new StoredField("path", note.toString()));
            writer.addDocument(doc);
        }
        assertFalse(search.reusable(legacy));
        var after = build();
        assertEquals(1, search.byContent("旧词").size());
        String segments;
        try (var directory = new NIOFSDirectory(after.directory());
             var reader = DirectoryReader.open(directory)) {
            segments = reader.getIndexCommit().getSegmentsFileName();
        }
        Files.writeString(after.directory().resolve(segments), "模拟损坏");
        assertFalse(search.reusable(after));
    }

    @Test
    void refusesOtherSourcesAndCannotWidenPermissionForAnUpdate() throws Exception {
        var previous = build();
        Path privateFile = Files.writeString(Files.createDirectory(source.root().resolve("私密"))
                .resolve("资料.txt"), "保密内容");
        var next = repository.prepareSnapshot(id);
        var restricted = new SearchService(repository, Set.of());
        var changed = List.of(FileMetadataReader.read(source, privateFile));
        assertThrows(IllegalArgumentException.class, () ->
                search.prepareUpdate(previous, null, source, changed, Set.of()));
        assertThrows(IllegalArgumentException.class, () ->
                restricted.prepareUpdate(next, previous, source, changed, Set.of()));
        var broader = new ScanSource(source.root(), AccessLevel.CONTENT, Map.of(), Set.of(), true);
        assertThrows(CancellationException.class, () -> search.prepareUpdate(next, previous, broader, changed, Set.of()));
        var otherId = repository.saveSource(new ScanSource(Files.createDirectory(temp.resolve("其他"))));
        var other = repository.prepareSnapshot(otherId);
        assertThrows(IllegalArgumentException.class, () -> search.prepareUpdate(next, other, source, changed, Set.of()));
        assertFalse(Files.exists(next.directory()));
        assertEquals(1, search.prepareUpdate(next, previous, source, changed, Set.of()).skipped());
        assertTrue(repository.publish(next, changed, Set.of()));
        assertTrue(search.byContent("保密内容").isEmpty());
        assertEquals(1, search.byName("资料").size());
    }

    @Test
    void abandonedUpdateDoesNotAffectPublishedFilesAndRevocationInvalidatesWaitingJob() throws Exception {
        var previous = build();
        var candidate = repository.prepareSnapshot(id);
        search.prepareUpdate(candidate, previous, source, List.of(), Set.of(note));
        assertEquals(0, paragraphs(candidate));
        candidate.cleanupIfObsolete();
        assertFalse(Files.exists(candidate.directory()));
        assertEquals(1, search.byContent("旧词").size());
        var delayed = repository.prepareSnapshot(id);
        repository.revoke(id);
        assertThrows(CancellationException.class, () ->
                search.prepareUpdate(delayed, previous, source, List.of(), Set.of(note)));
        assertFalse(Files.exists(delayed.directory()));
    }
}
