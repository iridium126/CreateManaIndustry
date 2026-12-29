package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.natives.NativeInstaller;
import static com.iridium126.createmanaindustry.infrastructure.natives.NativeInstaller.checksum;
import static com.iridium126.createmanaindustry.infrastructure.natives.NativeInstaller.digest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.neoforged.fml.loading.FMLPaths;

/** Loads CMI's independent DLL and checks the already loaded Sable image before passing a scene. */
public final class StormGeodeNative {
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
        NativeInstaller.requireWindowsX64();
        var release = verifiedRelease(rapier, version);
        Path gameDir = FMLPaths.GAMEDIR.get().toAbsolutePath();
        release.setProperty(DLL, checksum(release, "companion.dll.sha256"));
        Path extension = NativeInstaller.prepare(gameDir, "sable_lift", "sable-lift", release, DLL).resolve(DLL);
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
        var release = NativeInstaller.release("sable_lift");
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

    private static native String loadedRapierPath();

    static native boolean setIgnoringStaticTerrain(long scene, int runtimeBodyId, boolean ignore);
}
