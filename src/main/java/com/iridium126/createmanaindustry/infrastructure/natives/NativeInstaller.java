package com.iridium126.createmanaindustry.infrastructure.natives;

import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Shared local extraction only. No client dependencies or JNI initialization. */
public final class NativeInstaller {
    private NativeInstaller() {}

    @FunctionalInterface
    interface Source { InputStream open(String name) throws IOException; }

    public static void requireWindowsX64() throws IOException {
        if (!System.getProperty("os.name", "").startsWith("Windows")
                || !System.getProperty("os.arch", "").matches("(?i)amd64|x86_64"))
            throw new IOException("CMI native modules require Windows x64");
    }

    private static InputStream resource(String group, String name) throws IOException {
        String path = "/native/" + group + "/windows-x86_64/" + name;
        var stream = NativeInstaller.class.getResourceAsStream(path);
        if (stream == null) throw new IOException("Missing native resource " + path);
        return stream;
    }

    public static Properties release(String group) throws IOException {
        Properties release = new Properties();
        try (var input = resource(group, "release.properties")) {
            release.load(input);
        }
        return release;
    }

    public static String checksum(Properties release, String key) throws IOException {
        String value = release.getProperty(key, "");
        if (!value.matches("[0-9a-f]{64}")) throw new IOException("Invalid native checksum for " + key);
        return value;
    }

    public static Path prepare(Path game, String group, String module, Properties release, String... names)
            throws IOException {
        requireWindowsX64();
        return install(game, module, release, name -> resource(group, name), names);
    }

    static Path install(Path game, String module, Properties release, Source source, String... names)
            throws IOException {
        long start = System.nanoTime();
        var identity = sha256();
        for (String name : names) {
            identity.update(name.getBytes(StandardCharsets.UTF_8));
            identity.update((byte) 0);
            identity.update(HexFormat.of().parseHex(checksum(release, name)));
        }
        String id = HexFormat.of().formatHex(identity.digest());
        Path directory = game.toAbsolutePath().normalize().resolve(".cache/createmanaindustry/natives/windows-x86_64")
                .resolve(module).resolve(id);
        Files.createDirectories(directory);
        int extracted = 0;
        try (var channel = FileChannel.open(directory.resolve("install.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = acquire(channel, module)) {
            byte[] buffer = new byte[65536];
            for (String name : names) {
                Path file = directory.resolve(name);
                String expected = release.getProperty(name);
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                        if (expected.equals(copy(input, OutputStream.nullOutputStream(), buffer))) continue;
                    }
                }
                Path temp = Files.createTempFile(directory, "install", ".tmp");
                try {
                    try (var input = source.open(name);
                         var output = Files.newOutputStream(temp, LinkOption.NOFOLLOW_LINKS)) {
                        if (!expected.equals(copy(input, output, buffer)))
                            throw new IOException("Invalid bundled DLL " + name);
                    }
                    try {
                        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (AtomicMoveNotSupportedException unavailable) {
                        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                    }
                    extracted++;
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        }
        String version = switch (module) {
            case "particle-optix" -> release.getProperty("optixVersion");
            case "particle-dxr" -> release.getProperty("dxrVersion");
            case "sable-lift" -> release.getProperty("sable.version");
            default -> release.getProperty("sdk", "unknown");
        };
        LoggerFactory.getLogger(NativeInstaller.class).info(
                "[CMI/Native] {} {} ({}) verified {} DLLs, extracted {} in {} ms", module, version, id.substring(0, 12),
                names.length, extracted, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        return directory;
    }

    private static FileLock acquire(FileChannel channel, String module) throws IOException {
        long start = System.nanoTime();
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
            try {
                var lock = channel.tryLock();
                if (lock != null) return lock;
            } catch (OverlappingFileLockException busy) {
                // Another thread in this JVM is preparing the same bundle.
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Interrupted installing " + module);
            }
        }
        throw new IOException("Timed out installing " + module);
    }

    public static String digest(InputStream input) throws IOException {
        return copy(input, OutputStream.nullOutputStream(), new byte[65536]);
    }

    private static String copy(InputStream input, OutputStream output, byte[] buffer) throws IOException {
        var digest = sha256();
        for (int count; (count = input.read(buffer)) != -1;) {
            digest.update(buffer, 0, count);
            output.write(buffer, 0, count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
