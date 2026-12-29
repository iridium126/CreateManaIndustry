package com.iridium126.createmanaindustry.client.particles.engine.spatial;

import com.iridium126.createmanaindustry.infrastructure.natives.NativeInstaller;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Properties;
import net.neoforged.fml.loading.FMLPaths;

/** Prepare only the requested backend, independently of the launcher's LWJGL directory. */
public final class ParticleNativeModules {
    private static final Properties RELEASE = release();
    public static final String OPTIX_VERSION = RELEASE.getProperty("optixVersion");
    static final String DXR_VERSION = RELEASE.getProperty("dxrVersion");
    private static Path optix, dxr;

    private ParticleNativeModules() {}

    private static Properties release() {
        try {
            return NativeInstaller.release("particles");
        } catch (IOException failure) {
            throw new IllegalStateException("Particle native distribution is incomplete", failure);
        }
    }

    public static synchronized Path prepareOptix() throws IOException {
        if (optix == null) optix = prepare("particle-optix", "CmiParticleOptix.dll", OPTIX_VERSION);
        return optix;
    }

    static synchronized Path prepareDxr() throws IOException {
        if (dxr == null) dxr = prepare("particle-dxr", "CmiParticleDxr.dll", DXR_VERSION);
        return dxr;
    }

    private static Path prepare(String module, String name, String version) throws IOException {
        // Standalone GPU validation harnesses have no FML game directory.
        Path game = FMLPaths.GAMEDIR.get();
        Path dll = NativeInstaller.prepare(game == null ? Path.of("build/native-validation") : game,
                "particles", module, RELEASE, name).resolve(name);
        if (!PeFileVersion.read(dll).equals(version)) throw new IOException("Unexpected PE version for " + name);
        return dll;
    }
}
