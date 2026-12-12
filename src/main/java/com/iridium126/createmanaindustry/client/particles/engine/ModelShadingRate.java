package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL45;
import org.lwjgl.opengl.NVShadingRateImage;

import java.nio.ByteBuffer;

/**
 * Optional variable-rate shading for the opaque MODEL segments through
 * {@code GL_NV_shading_rate_image}, at a fixed 1 invocation per 2x2 pixels.
 *
 * <p>The shading rate is framebuffer/viewport state, not per-draw state: every
 * draw issued while the image is bound is affected. This class therefore scopes
 * it to the opaque MODEL draws themselves ({@link #begin()} / {@link #end()}):
 * the blended ghost segment and the LOD composite (it writes
 * {@code gl_FragDepth}) keep 1x1.
 *
 * <p>The image stores one constant palette index, so every tile a draw covers
 * is coarsened equally; it is sized to the current viewport because the
 * rasterizer samples it per texel rectangle of the framebuffer. It is disabled
 * entirely while object motion capture is active, because coarse shading would
 * make the motion vectors blocky.
 */
public final class ModelShadingRate {
    public static final ModelShadingRate INSTANCE = new ModelShadingRate();

    /** The only palette entry the image ever stores: 1 invocation per 2x2 pixels. */
    private static final int[] PALETTE = {NVShadingRateImage.GL_SHADING_RATE_1_INVOCATION_PER_2X2_PIXELS_NV};

    private int rateImage, tilesX, tilesY, texelWidth, texelHeight;
    private boolean open, previousEnable, failed;
    private int previousImage;

    private ModelShadingRate() {}

    /** Capability, configuration and the motion-capture exclusion. */
    public static boolean supported() {
        return ClientConfig.stormVariableRateShading
                && GL.getCapabilities().GL_NV_shading_rate_image
                && !XessFgRuntime.objectMotionCaptureActive();
    }

    /**
     * Scopes the 2x2 shading rate to the draws that follow, until {@link #end()}.
     *
     * @return true when the rate is bound, so the draws that follow are coarsened
     */
    public boolean begin() {
        if (open) throw new IllegalStateException("MODEL shading-rate scope is already open");
        if (failed || !supported()) return false;
        try {
            int[] viewport = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            if (texelWidth == 0) {
                texelWidth = Math.max(1, GL11.glGetInteger(NVShadingRateImage.GL_SHADING_RATE_IMAGE_TEXEL_WIDTH_NV));
                texelHeight = Math.max(1, GL11.glGetInteger(NVShadingRateImage.GL_SHADING_RATE_IMAGE_TEXEL_HEIGHT_NV));
            }
            int nextX = (Math.max(1, viewport[2]) + texelWidth - 1) / texelWidth;
            int nextY = (Math.max(1, viewport[3]) + texelHeight - 1) / texelHeight;
            if (nextX != tilesX || nextY != tilesY) allocate(nextX, nextY);

            previousEnable = GL11.glIsEnabled(NVShadingRateImage.GL_SHADING_RATE_IMAGE_NV);
            previousImage = GL11.glGetInteger(NVShadingRateImage.GL_SHADING_RATE_IMAGE_BINDING_NV);
            NVShadingRateImage.glShadingRateImagePaletteNV(0, 0, PALETTE);
            GL11.glEnable(NVShadingRateImage.GL_SHADING_RATE_IMAGE_NV);
            NVShadingRateImage.glBindShadingRateImageNV(rateImage);
            open = true;
            return true;
        } catch (RuntimeException | LinkageError failure) {
            // A driver that exposes the extension but rejects a call must never
            // break the frame; the segments keep rendering at 1x1.
            failed = true;
            open = false;
            org.slf4j.LoggerFactory.getLogger("createmanaindustry")
                    .warn("[particles] MODEL shading-rate image disabled: {}", failure.toString());
            return false;
        }
    }

    public void end() {
        if (!open) return;
        open = false;
        NVShadingRateImage.glBindShadingRateImageNV(previousImage);
        if (!previousEnable) GL11.glDisable(NVShadingRateImage.GL_SHADING_RATE_IMAGE_NV);
    }

    /** Direct-state allocation: no global texture binding is disturbed. */
    private void allocate(int nextX, int nextY) {
        if (rateImage != 0) GpuObjectNames.deleteTexture(rateImage);
        tilesX = nextX;
        tilesY = nextY;
        rateImage = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        GL45.glTextureStorage2D(rateImage, 1, GL30.GL_R8UI, tilesX, tilesY);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        // palette index 0 on every tile: one constant 2x2 rate
        GL44.glClearTexImage(rateImage, 0, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
    }
}
