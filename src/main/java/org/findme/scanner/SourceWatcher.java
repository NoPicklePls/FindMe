package org.findme.scanner;

import com.sun.nio.file.ExtendedWatchEventModifier;
import org.findme.access.AccessLevel;
import org.findme.access.AccessPolicy;
import org.findme.access.ScanSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;

/** 只报告变化的路径。事件可能合并或丢失，最终结果由扫描器重新核对。 */
public final class SourceWatcher implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SourceWatcher.class);
    private static final String PARTIAL = "部分目录未能监听，稍后重试";
    // Windows 逐个打开子目录会影响父目录改名，使用 JDK 的单根递归监听。
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private final WatchService service;
    private final Thread worker;
    private final BiConsumer<Long, Set<Path>> changed;
    private final BiConsumer<Long, String> warning;
    private final Map<Long, Source> sources = new HashMap<>();
    private final Map<WatchKey, Folder> folders = new HashMap<>();
    private boolean closed;

    private record Folder(Source source, Path path) {}

    private static final class Source {
        final long id;
        final ScanSource config;
        final Map<Path, WatchKey> keys = new HashMap<>();
        boolean warned;
        // 待通知的文件只由监听线程维护。短暂停顿合并连续保存，持续写入时至多等两秒。
        final Set<Path> pending = new HashSet<>();
        long first, last;

        Source(long id, ScanSource config) {
            this.id = id;
            this.config = config;
        }

        void record(Path path) {
            last = System.nanoTime();
            if (pending.isEmpty()) first = last;
            Path root = config.root();
            if (pending.contains(root)) return;
            if (path.equals(root) || pending.size() >= 1024) {
                pending.clear();
                pending.add(root);
            } else {
                // Windows 路径忽略大小写。Foo 改为 foo 时应保留最后一次通知的拼写。
                pending.remove(path);
                pending.add(path);
            }
        }

        boolean ready(long now) {
            return !pending.isEmpty() && (now - last >= TimeUnit.MILLISECONDS.toNanos(350)
                    || now - first >= TimeUnit.SECONDS.toNanos(2));
        }
    }

    public SourceWatcher(BiConsumer<Long, Set<Path>> changed, BiConsumer<Long, String> warning) throws IOException {
        this.changed = changed;
        this.warning = warning;
        service = FileSystems.getDefault().newWatchService();
        worker = Thread.ofPlatform().daemon().name("findme-watch").start(this::listen);
    }

    /** 在后台调用。先注册父目录再查找子目录，完成后调用方应做一次来源检查。 */
    public void watch(long id, ScanSource config) throws IOException {
        var source = new Source(id, config);
        synchronized (this) {
            if (closed) throw new IOException("文件监听已关闭");
            stop(id);
            if (config.level() == AccessLevel.NONE) throw new AccessDeniedException(config.root().toString());
            sources.put(id, source);
        }
        try {
            ScanService.checkRoot(config.root());
            if (WINDOWS) attach(source, config.root());
            else attachTree(source, config.root());
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                if (sources.get(id) == source) stop(id);
            }
            throw e;
        }
    }

    private synchronized boolean active(Source source) {
        return sources.get(source.id) == source && !Thread.currentThread().isInterrupted();
    }

    private void attachTree(Source source, Path start) throws IOException {
        var stack = new ArrayDeque<Path>();
        stack.push(start);
        while (!stack.isEmpty() && active(source)) {
            Path parent = stack.pop();
            try {
                FileMetadataReader.checkDirectoryChain(parent);
                attach(source, parent);
                try (var entries = Files.newDirectoryStream(parent)) {
                    FileMetadataReader.checkDirectoryChain(parent);
                    for (Path child : entries) {
                        if (!active(source)) return;
                        if (AccessPolicy.forDirectory(source.config, child) == AccessLevel.NONE) continue;
                        try {
                            if (FileMetadataReader.isPlainDirectory(FileMetadataReader.readAttributes(child))) {
                                stack.push(child);
                            }
                        } catch (NoSuchFileException ignored) {
                            // 列出目录后又被删除，父目录已在监听。
                        } catch (IOException | SecurityException e) {
                            warnOnce(source);
                        }
                    }
                } catch (DirectoryIteratorException e) {
                    throw e.getCause();
                }
            } catch (IOException | SecurityException e) {
                if (parent.equals(start)) throw e;
                if (!(e instanceof NoSuchFileException)) warnOnce(source);
            }
        }
    }

    private synchronized void attach(Source source, Path path) throws IOException {
        if (!active(source)) return;
        WatchKey key;
        try {
            key = WINDOWS
                    ? path.register(service, new WatchEvent.Kind<?>[]{ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY},
                            ExtendedWatchEventModifier.FILE_TREE)
                    : path.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY);
        } catch (LinkageError e) {
            // 精简运行时可能缺少 JDK 扩展，交给上层改用定时检查。
            throw new IOException("当前运行时不支持目录树监听", e);
        }
        // 同一个目录改名后，系统可能将原有的 key 关联到新路径。
        Folder previous = folders.put(key, new Folder(source, path));
        if (previous != null) previous.source.keys.remove(previous.path, key);
        WatchKey old = source.keys.put(path, key);
        if (old != null && old != key) {
            folders.remove(old);
            old.cancel();
        }
    }

    private synchronized void detach(Source source, Path path) {
        if (!source.keys.containsKey(path)) return;
        source.keys.entrySet().removeIf(entry -> {
            if (!entry.getKey().startsWith(path)) return false;
            folders.remove(entry.getValue());
            entry.getValue().cancel();
            return true;
        });
    }

    private void warnOnce(Source source) {
        synchronized (this) {
            if (source.warned || !active(source)) return;
            source.warned = true;
        }
        warning.accept(source.id, PARTIAL);
    }

    private void listen() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                WatchKey key = service.poll(80, TimeUnit.MILLISECONDS);
                if (key != null) collect(key);
                List<Source> current;
                synchronized (this) {
                    current = List.copyOf(sources.values());
                }
                long now = System.nanoTime();
                for (var source : current) {
                    if (!source.ready(now) || !active(source)) continue;
                    var batch = Set.copyOf(source.pending);
                    source.pending.clear();
                    changed.accept(source.id, batch);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ClosedWatchServiceException ignored) {
            // close() 会唤醒 poll。
        }
    }

    private void collect(WatchKey key) {
        Folder folder;
        synchronized (this) {
            folder = folders.get(key);
        }
        if (folder == null) return;
        var source = folder.source;
        Path parent = folder.path;
        try {
            FileMetadataReader.checkDirectoryChain(parent);
            for (var event : key.pollEvents()) {
                if (!active(source)) return;
                handle(source, parent, event);
            }
            if (key.reset()) return;
        } catch (IOException | SecurityException e) {
            // 监听期间父目录可能消失，或被替换成目录联接。
        }
        synchronized (this) {
            // 改名期间，同一个 key 可能已被新路径重新注册。
            if (folders.get(key) != folder || !active(source)) return;
            detach(source, parent);
        }
        if (parent.equals(source.config.root())) {
            synchronized (this) {
                if (!active(source)) return;
                stop(source.id);
            }
            warning.accept(source.id, "来源监听中断，稍后重试");
            changed.accept(source.id, Set.of(parent));
        } else {
            source.record(parent);
            try {
                FileMetadataReader.checkDirectoryChain(parent);
                warnOnce(source);
            } catch (IOException | SecurityException ignored) {
                // 子目录消失后，其父目录仍处于监听中。
            }
        }
    }

    private void handle(Source source, Path parent, WatchEvent<?> event) {
        if (event.kind() == OVERFLOW || !(event.context() instanceof Path name)) {
            // 可能漏掉新目录，需要上层重新安装监听并核查整个来源。
            source.record(source.config.root());
            warnOnce(source);
            return;
        }
        Path path = parent.resolve(name);
        if (AccessPolicy.forFile(source.config, path) == AccessLevel.NONE) return;
        if (WINDOWS && !path.getParent().equals(parent)) {
            // FILE_TREE 传来的是多级相对路径。先过滤排除项，再逐级拒绝链接与目录联接。
            try {
                FileMetadataReader.checkDirectoryChain(path.getParent());
            } catch (NoSuchFileException | NotDirectoryException ignored) {
                return;
            } catch (IOException | SecurityException e) {
                warnOnce(source);
                return;
            }
        }
        if (event.kind() == ENTRY_DELETE) {
            detach(source, path);
        } else {
            try {
                var attributes = FileMetadataReader.readAttributes(path);
                if (FileMetadataReader.isPlainDirectory(attributes)) {
                    if (AccessPolicy.forDirectory(source.config, path) == AccessLevel.NONE) return;
                    if (event.kind() != ENTRY_CREATE) return;
                    if (!WINDOWS) attachTree(source, path);
                } else if (!attributes.isRegularFile()) return;
            } catch (NoSuchFileException ignored) {
                // 临时文件可能在收到事件前就已删除。
            } catch (IOException | SecurityException e) {
                warnOnce(source);
            }
        }
        source.record(path);
    }

    public synchronized void stop(long id) {
        Source source = sources.remove(id);
        if (source == null) return;
        for (var key : source.keys.values()) {
            folders.remove(key);
            key.cancel();
        }
        source.keys.clear();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        sources.clear();
        folders.clear();
        worker.interrupt();
        try {
            service.close();
        } catch (IOException e) {
            LOG.warn("关闭文件监听失败", e);
        }
    }
}
