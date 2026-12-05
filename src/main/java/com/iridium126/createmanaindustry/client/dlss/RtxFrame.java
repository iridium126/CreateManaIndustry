package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;

/** A failed world frame must not reach either presentation backend. */
public final class RtxFrame {
    private static boolean discarded;
    private static int width, height;

    private RtxFrame() {}

    public static void begin(int outputWidth, int outputHeight) {
        discarded = false;
        width = outputWidth;
        height = outputHeight;
    }

    public static boolean discarded() {
        return discarded;
    }

    public static void fail(String stage, int inputWidth, int inputHeight, String nextPath, Throwable failure) {
        discarded = true;
        ShaderPackSession.current().worldFrameDiscarded();
        CreateManaIndustry.LOGGER.error(
                "[CMI/IterationRP] Dropping frame {}: {} failed ({}x{} -> {}x{}). Next frame: {}",
                ClientGpuScene.INSTANCE.renderFrameToken(), stage, inputWidth, inputHeight,
                width, height, nextPath, failure);
    }
}
