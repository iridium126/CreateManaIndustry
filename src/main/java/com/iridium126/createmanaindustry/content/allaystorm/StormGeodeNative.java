package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;
import net.neoforged.fml.loading.FMLPaths;

/** Loads CMI's independent DLL and checks the already loaded Sable image before passing a scene. */
public final class StormGeodeNative {
    private static final String ROOT = "/native/sable_lift/windows-x86_64/";
    private static final String DLL = "cmi_sable_lift.dll";
    private static final String STOCK_DLL = "sable_rapier_x86_64_windows.dll";

    private StormGeodeNative() {}

    /** Reuse only the stock Windows image from the same verified Sable release. */
    public static Path verifiedRapier(Class<?> rapier, Path directory, String name) {
        if (!STOCK_DLL.equals(name)) return null;
        Path library = directory.resolve(name).toAbsolutePath().normalize();
        if (!Files.isRegularFile(library, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            var sable = net.neoforged.fml.ModList.get().getModContainerById("sable").orElseThrow();
            var release = verifiedRelease(rapier, sable.getModInfo().getVersion().toString());
            try (var input = Files.newInputStream(library)) {
                if (!digest(input).equals(checksum(release, "sable.rapier.dll.sha256"))) return null;
            }
            CreateManaIndustry.LOGGER.info("Reusing verified Sable Rapier library {}", library);
            return library;
        } catch (IOException | SecurityException unavailable) {
            CreateManaIndustry.LOGGER.debug("Using Sable's native extractor: {}", unavailable.getMessage());
            return null;
        }
    }

    static void load(Class<?> rapier, String version) throws IOException {
        if (!Boolean.parseBoolean(System.getProperty("cmi.geode.sableExtension", "true"))) {
            throw new IOException("disabled by cmi.geode.sableExtension");
        }
        if (!System.getProperty("os.name", "").startsWith("Windows")
                || !System.getProperty("os.arch", "").matches("(?i)amd64|x86_64")) {
            throw new IOException("the extension requires Windows x64");
        }

        var release = verifiedRelease(rapier, version);
        Path gameDir = FMLPaths.GAMEDIR.get().toAbsolutePath();
        Path extension = install(gameDir, checksum(release, "companion.dll.sha256"));
        System.load(extension.toString());

        String loaded = loadedRapierPath();
        if (loaded == null) throw new IOException("could not identify a unique loaded Sable Rapier DLL");
        Path loadedFile = Path.of(loaded);
        if (!Files.isSameFile(loadedFile, gameDir.resolve(".sable/natives").resolve(STOCK_DLL))) {
            throw new IOException("Sable Rapier was loaded from an unexpected path");
        }
        try (var input = Files.newInputStream(loadedFile)) {
            if (!digest(input).equals(checksum(release, "sable.rapier.dll.sha256"))) {
                throw new IOException("loaded Sable Rapier DLL fingerprint does not match the validated build");
            }
        }
        CreateManaIndustry.LOGGER.info("Enabled CMI geode terrain filtering with official Sable {} at {}",
                version, loadedFile);
    }

    private static Properties verifiedRelease(Class<?> rapier, String version) throws IOException {
        var release = new Properties();
        try (var input = resource("release.properties")) {
            release.load(input);
        }
        if (!version.equals(release.getProperty("sable.version"))) {
            throw new IOException("Sable " + version + " is outside the validated native ABI");
        }
        try (var input = rapier.getResourceAsStream("Rapier3D.class")) {
            if (input == null || !digest(input).equals(checksum(release, "sable.rapier.class.sha256"))) {
                throw new IOException("unrecognized Sable Rapier3D class");
            }
        }
        return release;
    }

    private static Path install(Path gameDir, String expected) throws IOException {
        Path directory = gameDir.resolve(".cache/cmi-sable-lift").resolve(expected);
        Path library = directory.resolve(DLL);
        Files.createDirectories(directory);
        try (var lockFile = FileChannel.open(directory.resolve("install.lock"),
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = lockFile.lock()) {
            if (Files.isRegularFile(library)) {
                try (var input = Files.newInputStream(library)) {
                    if (digest(input).equals(expected)) return library;
                }
            }
            Path staged = Files.createTempFile(directory, "extension", ".tmp");
            try {
                try (var input = resource(DLL)) {
                    Files.copy(input, staged, StandardCopyOption.REPLACE_EXISTING);
                }
                try (var input = Files.newInputStream(staged)) {
                    if (!digest(input).equals(expected)) throw new IOException("invalid CMI extension checksum");
                }
                Files.move(staged, library, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(staged);
            }
        }
        return library;
    }

    private static InputStream resource(String name) throws IOException {
        InputStream stream = StormGeodeNative.class.getResourceAsStream(ROOT + name);
        if (stream == null) throw new IOException("missing CMI native resource " + name);
        return stream;
    }

    private static String checksum(Properties release, String key) throws IOException {
        String value = release.getProperty(key, "");
        if (!value.matches("[0-9a-f]{64}")) throw new IOException("invalid CMI checksum entry " + key);
        return value;
    }

    private static String digest(InputStream input) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            new DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static native String loadedRapierPath();

    static native boolean setIgnoringStaticTerrain(long scene, int runtimeBodyId, boolean ignore);
}
