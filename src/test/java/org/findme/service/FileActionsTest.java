package org.findme.service;

import org.findme.access.AccessLevel;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.service.FileActions.Action;
import org.findme.storage.ScanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FileActionsTest {
    @TempDir Path temp;
    private ScanRepository repository;
    private ScanSource source;
    private FileMetadata file;
    private long id;
    private final List<Action> launches = new ArrayList<>();
    private final FileActions actions = new FileActions((action, path) -> {
        assertEquals(file.path(), path);
        launches.add(action);
    });

    @BeforeEach
    void prepare() throws Exception {
        repository = new ScanRepository(temp.resolve("测试.db"));
        var root = Files.createDirectory(temp.resolve("作业"));
        source = new ScanSource(root);
        id = repository.saveProfile(0, "课程", source, false);
        var path = Files.createDirectory(root.resolve("定稿")).resolve("实验报告, A&B 100%.txt");
        file = FileMetadataReader.read(source, Files.writeString(path, "仅文件信息"));
        repository.replaceFiles(id, List.of(file));
    }

    @Test
    void explicitActionsUseTheSelectedMetadataOnlyDocument() throws Exception {
        var other = Files.writeString(source.root().resolve(file.fileName()), "同名文档");
        repository.replaceFiles(id, List.of(file, FileMetadataReader.read(source, other)));
        assertEquals(file.fileName(), actions.perform(repository, file, Action.COPY_NAME));
        assertEquals(file.path().toString(), actions.perform(repository, file, Action.COPY_PATH));
        assertTrue(launches.isEmpty());
        assertEquals("", actions.perform(repository, file, Action.OPEN));
        assertEquals("", actions.perform(repository, file, Action.REVEAL));
        assertEquals(List.of(Action.OPEN, Action.REVEAL), launches);
    }

    @Test
    void explorerReceivesOneQuotedAbsolutePathWithoutAShell() {
        var command = FileActions.explorerCommand(temp, file.path());
        assertEquals(List.of(temp.resolve("explorer.exe").toString(), "/select,",
                "\"" + file.path() + "\""), command);
    }

    @Test
    void requestsConfirmationForScriptsShortcutsAndPrograms() {
        for (String name : List.of("实验报告.pdf.ExE", "快捷方式.lnk", "脚本.CmD", ".cmd", "命令.ps1", "程序.jar", "网站.url")) {
            var candidate = FileMetadata.of(source.root().resolve(name), 0, Instant.EPOCH, Instant.EPOCH);
            assertTrue(FileActions.requiresConfirmation(candidate), name);
        }
        assertFalse(FileActions.requiresConfirmation(file));
    }

    @Test
    void allowsCommonDocumentsAndExtensionlessFilesWithoutConfirmation() {
        for (String safe : List.of("课程报告.pdf", "笔记.DOCX", "v1.2.归档.txt", "截图.PNG", "README", ".gitignore")) {
            var candidate = FileMetadata.of(source.root().resolve(safe), 0, Instant.EPOCH, Instant.EPOCH);
            assertFalse(FileActions.requiresConfirmation(candidate), safe);
        }
        for (String risky : List.of("批处理.BAT", "脚本.Vbs", "注册表.REG", "应用.HTA")) {
            var candidate = FileMetadata.of(source.root().resolve(risky), 0, Instant.EPOCH, Instant.EPOCH);
            assertTrue(FileActions.requiresConfirmation(candidate), risky);
        }
    }

    @Test
    void rejectsStaleResultsAfterEditingOrMovingTheFile() throws Exception {
        Files.writeString(file.path(), "修改后的文本明显更长");
        var changed = assertThrows(IOException.class, () -> actions.perform(repository, file, Action.OPEN));
        assertTrue(changed.getMessage().contains("更改"));
        var updated = FileMetadataReader.read(source, file.path());
        repository.replaceFiles(id, List.of(updated));
        assertFalse(repository.isIndexed(id, file));
        assertTrue(repository.isIndexed(id, updated));
        Files.move(file.path(), source.root().resolve("新文件名.txt"));
        var missing = assertThrows(IOException.class, () -> actions.perform(repository, updated, Action.REVEAL));
        assertTrue(missing.getMessage().contains("移动"));
        assertTrue(launches.isEmpty());
    }

    @Test
    void rejectsPausedRevokedAndExcludedFiles() throws Exception {
        long paused = repository.saveProfile(id, "课程", source, true);
        rejected(file);
        var excluded = new ScanSource(source.root(), AccessLevel.CONTENT, Map.of(), Set.of(Path.of("定稿")), true);
        long restricted = repository.saveProfile(paused, "课程", excluded, false);
        rejected(file);
        repository.revoke(restricted);
        rejected(file);
    }

    @Test
    void rejectsUnindexedAndUntrustedPaths() throws Exception {
        var outside = Files.writeString(temp.resolve("外部.txt"), "越界");
        rejected(FileMetadataReader.read(new ScanSource(temp), outside));
        var alias = source.root().resolve("子目录").resolve("..").resolve("定稿").resolve(file.fileName());
        rejected(FileMetadata.of(alias, file.sizeBytes(), file.creationTime(), file.lastModifiedTime()));
        repository.replaceFiles(id, List.of());
        rejected(file);
    }

    @Test
    void doesNotLaunchADirectoryInPlaceOfTheIndexedFile() throws Exception {
        Files.delete(file.path());
        Files.createDirectory(file.path());
        rejected(file);
    }

    @Test
    void explainsLaunchFailureWithoutTryingAnotherFile() {
        var unavailable = new FileActions((action, path) -> {
            launches.add(action);
            throw new IOException("no application");
        });
        var problem = assertThrows(IOException.class, () -> unavailable.perform(repository, file, Action.OPEN));
        assertTrue(problem.getMessage().contains("默认应用"));
        assertEquals(List.of(Action.OPEN), launches);
    }

    private void rejected(FileMetadata candidate) {
        for (var action : Action.values()) {
            var problem = assertThrows(IOException.class, () -> actions.perform(repository, candidate, action));
            assertFalse(problem.getMessage().isBlank());
        }
        assertTrue(launches.isEmpty());
    }
}
