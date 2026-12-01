package com.github.claudecodegui.hooks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 插件私有 hook 状态存储(移植上游 {@code HookLocalStorage},状态根改用本地约定的
 * {@code ~/.codemoss/hooks}):按源文件身份哈希分桶,目录收紧为 rwx------
 * (POSIX,Windows 退回默认 ACL)。项目配置里绝不落恢复副本。
 */
final class HookLocalStorage {

    private static final Map<Path, Semaphore> LOCAL_LOCKS = new ConcurrentHashMap<>();

    private HookLocalStorage() {
    }

    static Path directory(Path userHome, String kind, Path source) {
        Path identity = source.toAbsolutePath().normalize();
        try {
            identity = identity.toRealPath();
        } catch (IOException ignored) {
            // 缺失的配置文件也需要稳定分桶(首条状态项)
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.toString().getBytes(StandardCharsets.UTF_8));
            return userHome.toAbsolutePath().normalize().resolve(".codemoss").resolve("hooks")
                    .resolve(kind).resolve(HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    static void prepare(Path userHome, Path directory) throws IOException {
        Path home = userHome.toAbsolutePath().normalize();
        if (!directory.startsWith(home.resolve(".codemoss").resolve("hooks"))) {
            throw new IOException("Invalid private hook storage path");
        }
        Path current = home;
        for (Path component : home.relativize(directory)) {
            current = current.resolve(component);
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    try {
                        Files.createDirectory(current,
                                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                    } catch (UnsupportedOperationException ignored) {
                        Files.createDirectory(current);
                    }
                } catch (java.nio.file.FileAlreadyExistsException ignored) {
                    // 并发初始化共享父目录
                }
            }
            java.nio.file.attribute.BasicFileAttributes attributes = Files.readAttributes(current,
                    java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw new IOException("Private hook storage must not be redirected");
            }
            if (Files.getFileAttributeView(current, PosixFileAttributeView.class) != null) {
                Files.setPosixFilePermissions(current, PosixFilePermissions.fromString("rwx------"));
            }
        }
    }

    static void restrictFile(Path file) throws IOException {
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }

    /** 本 JVM 内的竞争者不得 open/close 已被本进程锁住的 inode(POSIX 语义补强)。 */
    static SourceLock tryLock(Path file) throws IOException {
        Path identity = file.getParent().toRealPath().resolve(file.getFileName());
        Semaphore local = LOCAL_LOCKS.computeIfAbsent(identity, ignored -> new Semaphore(1));
        if (!local.tryAcquire()) {
            return null;
        }
        java.nio.channels.FileChannel channel = null;
        java.nio.channels.FileLock lock = null;
        boolean retained = false;
        try {
            channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            try {
                lock = channel.tryLock();
            } catch (java.nio.channels.OverlappingFileLockException error) {
                return null;
            }
            if (lock == null) {
                return null;
            }
            restrictFile(file);
            retained = true;
            return new SourceLock(channel, lock, local);
        } finally {
            if (!retained) {
                try {
                    if (lock != null) {
                        lock.release();
                    }
                } finally {
                    try {
                        if (channel != null) {
                            channel.close();
                        }
                    } finally {
                        local.release();
                    }
                }
            }
        }
    }

    static final class SourceLock implements AutoCloseable {
        private final java.nio.channels.FileChannel channel;
        private final java.nio.channels.FileLock lock;
        private final Semaphore local;
        private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

        private SourceLock(java.nio.channels.FileChannel channel, java.nio.channels.FileLock lock, Semaphore local) {
            this.channel = channel;
            this.lock = lock;
            this.local = local;
        }

        @Override
        public void close() throws IOException {
            if (closed.compareAndSet(false, true)) {
                try {
                    lock.release();
                } finally {
                    try {
                        channel.close();
                    } finally {
                        local.release();
                    }
                }
            }
        }
    }
}
