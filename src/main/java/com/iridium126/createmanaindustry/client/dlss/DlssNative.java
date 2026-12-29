package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.infrastructure.natives.NativeBundle;
import java.io.IOException;
import java.nio.file.Path;

final class DlssNative {
    static final int SLOTS = 3;
    private static final String BRIDGE = "CmiDlssSr.dll";
    static final NativeBundle BUNDLE = new NativeBundle("dlss", "310.6.0", "nvngx_dlss.dll", BRIDGE);
    private static Path installed;

    private DlssNative() {}

    static synchronized Path load(Path gameDir) throws IOException {
        if (installed != null) return installed;
        Path path = BUNDLE.poll(gameDir);
        if (path == null) return null;
        // NGX resolves nvngx_dlss.dll via PathListInfo during session creation.
        System.load(path.resolve(BRIDGE).toString());
        installed = path;
        return path;
    }

    static native long create(long luid, int width, int height, int outputWidth, int outputHeight,
                              boolean hdr, String runtimePath, String cachePath);
    static native void destroy(long session);
    static native void exportTextures(long session, int slot, long[] output);
    static native void closeHandle(long handle);
    static native boolean available(long session, int slot);
    static native void evaluate(long session, int slot, long token, float jitterX, float jitterY, float elapsedMs,
                                boolean reset, boolean profile);
    static native double pollGpuTime(long session, int slot);
}
