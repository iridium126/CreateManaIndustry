package com.iridium126.createmanaindustry.client.xessfg;

import com.iridium126.createmanaindustry.infrastructure.natives.NativeBundle;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

final class XessFgNative {
    static final int GEOMETRY_SLOTS = 4, SLOT_COUNT = GEOMETRY_SLOTS + 1;
    static final int PRODUCER_BACKPRESSURE = -2;
    static final int GEOMETRY = 0, COLOR = 1, HUD_BASE = 2;
    static final int GPU_PROFILE_FIELDS = 23, CLOCK_PROFILE_FIELDS = 10, PRESENT_RESULT_CAPACITY = SLOT_COUNT * 4;
    static final int GPU_HUD_COPY_ROUTE = 19;
    static final int CONSTANT_BYTES = 152;
    static final int REPROJECTION_BYTES = 144;
    private static final String[] LIBRARIES = {"libxell.dll", "libxess_fg.dll", "CmiXessFg.dll"};
    static final NativeBundle BUNDLE = new NativeBundle("xessfg", "3.0.2", LIBRARIES);
    private static boolean loaded;

    private XessFgNative() {}

    static synchronized boolean load(Path gameDir) throws IOException {
        if (loaded) return true;
        Path directory = BUNDLE.poll(gameDir);
        if (directory == null) return false;
        for (String library : LIBRARIES) System.load(directory.resolve(library).toString());
        loaded = true;
        return true;
    }

    static native int adapter(long luid);
    static native long create(long hwnd, long renderLuid, long generationLuid, int width, int height, int transport,
                              boolean topLevel, int geometryWidth, int geometryHeight, int multiplier, int padX, int padY);
    static native long[] exportGroup(long session, int slot, int group);
    static native void closeHandle(long handle);
    static native int acquire(long session, long sequence, long captureFrame, boolean colorOnly);
    static native int slotsInUse(long session);
    static native long admissionState(long session, boolean eligible, boolean recovering);
    static native int interpolatedFrames(long session);

    static final class Unavailable extends IllegalStateException {
        Unavailable(String message) { super(message); }
    }
    static native void waitForSlot(long session, boolean colorOnly);
    static native void waitForProducer(long session, boolean colorOnly);
    static native void submitGeometry(long session, int slot, long sequence, ByteBuffer reprojection, boolean overrides);
    static native void submitHudless(long session, int slot, long sequence);
    static native void submitColor(long session, int slot, long sequence, boolean full);
    static native boolean discard(long session, int slot, long sequence);
    static native int configureCamera(long session, long hwnd, boolean enable);
    static native void cameraPoll(long session, boolean active);
    static native void cameraStart(long session, int frame, float scaleX, float scaleY);
    static native void cameraView(long session, float yaw, float pitch, float fx, float fy);
    static native int pollCamera(long session, ByteBuffer output);
    static native int sleep(long session, int frameId);
    static native void marker(long session, int frameId, int marker);
    static native boolean enqueuePresent(long session, int slot, int frameId, long sequence, boolean interpolate,
                                         boolean vsync, ByteBuffer constants, long captureFrame);
    static native void waitForPresentSpace(long session);
    static native int pollPresents(long session, ByteBuffer output);
    static native int pollGpuProfile(long session, ByteBuffer output);
    static native void sampleClocks(long session, ByteBuffer output);
    static native void destroy(long session);
}
