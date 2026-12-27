package org.findme.search;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.DirectoryScanner;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.ScanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DuplicateFinderTest {
    @TempDir Path temp;
    private ScanSource source;
    private ScanRepository repository;
    private DuplicateFinder finder;
    private long id;

    @BeforeEach
    void setUp() throws Exception {
        source = new ScanSource(Files.createDirectory(temp.resolve("草稿")), AccessLevel.CONTENT,
                Map.of(), Set.of(), true);
        repository = new ScanRepository(temp.resolve("库.db"));
        id = repository.saveSource(source);
        finder = new DuplicateFinder(repository, () -> false);
    }

    private FileMetadata write(String name, String text) throws IOException {
        return FileMetadataReader.read(source, Files.writeString(source.root().resolve(name), text));
    }

    @Test
    void comparesAcrossSourcesOnlyWithinTheSelectedRowsAndKeepsEveryOriginal() throws Exception {
        var a = write("作业.txt", "原件");
        var b = write("另一份", "修改");
        var c = write("副本.bin", "原件");
        var omitted = write("未选中", "原件");
        var d = write("备份", "修改");
        repository.replaceFiles(id, List.of(a, b, c, omitted, d));
        var other = new ScanSource(Files.createDirectory(temp.resolve("下载")), AccessLevel.CONTENT,
                Map.of(), Set.of(), true);
        var e = FileMetadataReader.read(other, Files.copy(a.path(), other.root().resolve("作业.txt")));
        repository.replaceFiles(repository.saveSource(other), List.of(e));

        var report = finder.find(List.of(a, b, c, c, d, e));
        assertEquals(5, report.eligible());
        assertEquals(List.of(List.of(a, c, e), List.of(b, d)), report.groups());
        assertTrue(report.failures().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> report.groups().getFirst().clear());
        assertEquals("原件", Files.readString(a.path()));
        assertEquals("原件", Files.readString(c.path()));
        assertEquals("原件", Files.readString(e.path()));
    }

    @Test
    void onlyChecksIndexedContentUnderTheEffectiveChildRule() throws Exception {
        Path shared = Files.createDirectory(source.root().resolve("共享"));
        Path excluded = shared.resolve("私密.txt");
        Path meta = Files.writeString(source.root().resolve("仅属性"), "原件");
        Files.writeString(excluded, "原件");
        Files.writeString(shared.resolve("甲"), "原件");
        Files.writeString(shared.resolve("乙"), "原件");
        var restricted = new ScanSource(source.root(), AccessLevel.METADATA,
                Map.of(Path.of("共享"), AccessLevel.CONTENT), Set.of(Path.of("共享", "私密.txt")), true);
        long current = repository.saveSource(restricted);
        var indexed = DirectoryScanner.scan(restricted).files();
        repository.replaceFiles(current, indexed);
        var request = new ArrayList<>(indexed);
        request.add(FileMetadataReader.read(source, excluded));
        // 只要尝试复核这两个磁盘路径就会报错。无授权的路径不能出现在报告任何位置。
        Files.delete(meta);
        Files.delete(excluded);
        var report = finder.find(request);
        assertEquals(2, report.eligible());
        assertTrue(report.failures().isEmpty());
        assertEquals(1, report.groups().size());
        assertEquals(2, report.groups().getFirst().size());
        repository.revoke(current);
        assertEquals(new DuplicateFinder.Report(List.of(), 0, List.of()), finder.find(request));
    }

    @Test
    void rejectsStaleIndexRowsAndFilesCreatedSinceTheScan() throws Exception {
        var a = write("甲", "A");
        var b = write("乙", "A");
        var stale = write("索引过期", "A");
        var current = write("索引过期", "替换");
        repository.replaceFiles(id, List.of(a, b, current));
        var addition = write("未收录", "A");
        var report = finder.find(List.of(a, b, stale, addition));
        assertEquals(2, report.eligible());
        assertEquals(List.of(List.of(a, b)), report.groups());
        assertEquals(List.of(stale, addition), report.failures().stream().map(DuplicateFinder.Failure::file).toList());
    }

    @Test
    void skipsUniqueSizesAndReportsChangedMissingAndNonRegularFilesIndividually() throws Exception {
        var a = write("甲", "A");
        var b = write("乙", "A");
        var changed = write("改写", "A");
        var missing = write("已删除", "A");
        var folder = write("变目录", "A");
        var unique = write("唯一大小", "longer");
        var input = List.of(a, changed, missing, folder, b, unique);
        repository.replaceFiles(id, input);
        Files.writeString(changed.path(), "AB");
        Files.delete(missing.path());
        Files.delete(folder.path());
        Files.createDirectory(folder.path());
        Files.delete(unique.path());

        var report = finder.find(input);
        assertEquals(6, report.eligible());
        assertEquals(List.of(List.of(a, b)), report.groups());
        assertEquals(List.of(changed, missing, folder),
                report.failures().stream().map(DuplicateFinder.Failure::file).toList());
        assertTrue(report.failures().stream().noneMatch(failure -> failure.message().isBlank()));
    }

    @Test
    void handlesZeroLengthFilesAndRepeatedSelections() throws Exception {
        var a = write("a", "");
        var b = write("b", "");
        repository.replaceFiles(id, List.of(a, b));
        assertEquals(List.of(List.of(b, a)), finder.find(List.of(b, a)).groups());
        assertTrue(finder.find(List.of(a, a)).groups().isEmpty());
        assertEquals(0, finder.find(List.of()).eligible());
    }

    @Test
    void checksTheLastPartialBlockAndRejectsLengthChanges() throws Exception {
        String prefix = "A".repeat(64 * 1024);
        var a = write("a", prefix + "1");
        var b = write("b", prefix + "2");
        var c = write("c", prefix + "1");
        var input = List.of(a, b, c);
        repository.replaceFiles(id, input);
        assertEquals(List.of(List.of(a, c)), finder.find(input).groups());
        assertFalse(DuplicateFinder.sameBytes(a, b, () -> false));
        Files.writeString(c.path(), prefix + "12");
        assertThrows(IOException.class, () -> DuplicateFinder.sameBytes(a, c, () -> false));
        Files.writeString(c.path(), prefix);
        assertThrows(IOException.class, () -> DuplicateFinder.sameBytes(a, c, () -> false));
    }

    @Test
    void stopsOnCancellationIncludingBetweenBlocks() throws Exception {
        var a = write("a", "A".repeat(128 * 1024));
        var b = write("b", "A".repeat(128 * 1024));
        var stop = new DuplicateFinder(repository, () -> true);
        assertThrows(CancellationException.class, () -> stop.find(List.of(a, b)));
        var checks = new AtomicInteger();
        assertThrows(CancellationException.class, () -> DuplicateFinder.sameBytes(a, b,
                () -> checks.incrementAndGet() >= 3));
    }

    @Test
    void invalidatesComparisonAfterRescanOrChangeOfAuthority() throws Exception {
        var input = List.of(write("a", "A"), write("b", "A"));
        repository.replaceFiles(id, input);
        var beforeScan = new ComparisonScope(repository, () -> false);
        assertEquals(2, beforeScan.candidates(input, new ArrayList<>()).size());
        repository.replaceFiles(id, input);
        assertThrows(CancellationException.class, beforeScan::requireCurrent);
        var beforeRevoke = new ComparisonScope(repository, () -> false);
        repository.saveSource(new ScanSource(source.root()));
        assertThrows(CancellationException.class, beforeRevoke::requireCurrent);
        assertEquals(new DuplicateFinder.Report(List.of(), 0, List.of()), finder.find(input));
    }
}
