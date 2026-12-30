package org.findme.service;

import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.findme.model.FileMetadata;
import org.findme.scanner.FileMetadataReader;
import org.findme.storage.ScanRepository;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 在后台复核用户选中的结果。仅显式打开时将文件交给系统，复制操作只返回文本。 */
public final class FileActions {
    public enum Action { OPEN, REVEAL, COPY_PATH, COPY_NAME }

    @FunctionalInterface
    public interface Launcher {
        void launch(Action action, Path path) throws IOException;
    }

    private static final Set<String> CONFIRM = Set.of(
            "exe", "com", "scr", "pif", "cpl", "msc", "msi", "msp", "mst", "msix", "appx",
            "msixbundle", "appxbundle", "appinstaller", "application", "appref-ms", "hta",
            "bat", "cmd", "ps1", "psm1", "psd1", "vbs", "vbe", "js", "jse", "wsf", "wsh",
            "wsc", "sh", "bash", "py", "pyw", "pl", "rb", "jar", "jnlp", "reg", "inf",
            "lnk", "url", "website", "scf", "chm", "sct", "diagcab", "gadget", "library-ms");
    private static final String STALE = "文件已移动或更改，请刷新后重新选择";
    private final Launcher launcher;

    public FileActions() {
        this(FileActions::launch);
    }

    public FileActions(Launcher launcher) {
        this.launcher = launcher;
    }

    public static boolean requiresConfirmation(FileMetadata file) {
        // 按实际文件名判断，也覆盖文件名恰好为 “.cmd” 这种无主名的情况。
        String name = file.path().getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot >= 0 && CONFIRM.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    public String perform(ScanRepository repository, FileMetadata file, Action action) throws IOException, SQLException {
        var path = file.path();
        if (!path.isAbsolute() || !path.equals(path.normalize())) {
            throw new IOException("文件路径无效，请重新选择");
        }
        var entry = repository.sources().entrySet().stream()
                .filter(e -> AccessPolicy.forFile(e.getValue(), path) != AccessLevel.NONE)
                .findFirst().orElseThrow(() -> new IOException("文件来源已暂停或授权已变更，请检查文件来源"));
        long id = entry.getKey();
        if (!repository.isIndexed(id, file)) throw new IOException(STALE);
        checkFile(entry.getValue(), file);
        // 磁盘或移动设备响应期间可能发生暂停、撤销或索引切换。
        if (!repository.isIndexed(id, file)) throw new IOException(STALE);
        if (Thread.currentThread().isInterrupted()) throw new IOException("操作已取消");
        if (action == Action.COPY_PATH) return path.toString();
        if (action == Action.COPY_NAME) return file.fileName();
        try {
            launcher.launch(action, path);
            return "";
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException | SecurityException e) {
            throw new IOException(action == Action.OPEN
                    ? "无法打开文件，请检查默认应用和访问权限"
                    : "无法定位文件，请检查文件是否仍在原位置", e);
        }
    }

    private static void checkFile(ScanSource source, FileMetadata file) throws IOException {
        var path = file.path();
        FileMetadata actual;
        try {
            actual = FileMetadataReader.read(source, path);
            if (!Files.isReadable(path)) throw new AccessDeniedException(path.toString());
        } catch (NoSuchFileException e) {
            throw new IOException("文件已移动、删除或来源离线，请刷新后重试", e);
        } catch (AccessDeniedException | SecurityException e) {
            throw new IOException("没有读取权限，请检查文件和来源权限", e);
        } catch (NotDirectoryException e) {
            throw new IOException("文件所在目录已更改或包含链接，请刷新后重试", e);
        } catch (IOException e) {
            throw new IOException("文件不可访问或已不是普通文件，请刷新后重试", e);
        }
        if (!file.equals(actual)) throw new IOException(STALE);
    }

    private static void launch(Action action, Path path) throws IOException {
        if (action == Action.OPEN) {
            Desktop.getDesktop().open(path.toFile());
        } else if (java.io.File.separatorChar == '\\') {
            String system = System.getenv("SystemRoot");
            if (system == null || !Path.of(system).isAbsolute()) throw new IOException("无法确定系统目录");
            new ProcessBuilder(explorerCommand(Path.of(system), path)).start();
        } else {
            Desktop.getDesktop().browseFileDirectory(path.toFile());
        }
    }

    static List<String> explorerCommand(Path system, Path path) {
        // 直接调用资源管理器，独立的引号参数还可避免将文件名中的逗号解释为选项分隔符。
        return List.of(system.resolve("explorer.exe").toString(), "/select,", "\"" + path + "\"");
    }
}
