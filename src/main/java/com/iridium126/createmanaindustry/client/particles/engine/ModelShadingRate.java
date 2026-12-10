package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL45;
import org.lwjgl.opengl.NVShadingRateImage;

import static com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.*;

/**
 * Optional variable-rate shading for the MODEL segments through
 * {@code GL_NV_shading_rate_image}.
 *
 * <p>The shading rate is framebuffer/viewport state, not per-draw state: every
 * draw issued while the image is bound is affected. This class therefore scopes
 * it to the MODEL draws themselves ({@link #begin()} / {@link #end()}) and
 * leaves every tile that no MODEL instance projected into at 1x1.
 *
 * <p>The rate is chosen per instance from its projected body height, which is
 * exactly the quantity that makes a coarse alpha test invisible: a cutout
 * {@code discard} is evaluated once per coarse pixel, so only instances that
 * cover a few pixels may be coarsened. The reduction is a plain
 * {@code atomicMin} over a uint buffer (core GL 4.2), and a second pass maps
 * the reduced index into the R8UI image the rasterizer samples. Tiles nobody
 * touched keep the cleared sentinel and are converted back to 1x1, so anything
 * that is not a MODEL instance is never coarsened.
 *
 * <p>Deliberately NOT applied to the LOD composite (it writes
 * {@code gl_FragDepth}), and disabled entirely while object motion capture is
 * active, because coarse shading would make both the written depth and the
 * motion vectors blocky.
 */
public final class ModelShadingRate implements AutoCloseable {
    public static final ModelShadingRate INSTANCE = new ModelShadingRate();

    /** The one engine binding point left free by the generated resource table. */
    private static final int INDEX_BINDING = 26;
    /** Covers the whole storm capacity; the shader early-outs past the live count. */
    private static final int INDEX_GROUPS = 2048;
    private static final float FINE_PIXELS = 24f, MID_PIXELS = 8f;
    private static final int[] PALETTE = {
            NVShadingRateImage.GL_SHADING_RATE_1_INVOCATION_PER_PIXEL_NV,
            NVShadingRateImage.GL_SHADING_RATE_1_INVOCATION_PER_2X2_PIXELS_NV,
            NVShadingRateImage.GL_SHADING_RATE_1_INVOCATION_PER_4X4_PIXELS_NV};
    private static final int[] IMAGE_STATE = {GL42.GL_IMAGE_BINDING_NAME, GL42.GL_IMAGE_BINDING_LEVEL,
            GL42.GL_IMAGE_BINDING_LAYERED, GL42.GL_IMAGE_BINDING_LAYER, GL42.GL_IMAGE_BINDING_ACCESS,
            GL42.GL_IMAGE_BINDING_FORMAT};

    private int fill, convert, indexBuffer, rateImage;
    private String fillSource, convertSource;
    private int tilesX, tilesY, texelWidth, texelHeight;
    private long stamp = -1;
    private boolean open, previousEnable, failed;
    private int previousImage;

    private ModelShadingRate() {}

    /** Capability, configuration and the motion-capture exclusion. */
    public static boolean supported() {
        return ClientConfig.modelVrs
                && GL.getCapabilities().GL_NV_shading_rate_image
                && !XessFgRuntime.objectMotionCaptureActive();
    }

    /** True when this frame's image is ready and {@link #begin()} will bind it. */
    public boolean active() {
        return stamp == ClientGpuScene.INSTANCE.renderFrameToken() && rateImage != 0;
    }

    /**
     * Builds this frame's shading-rate image from the committed permutation.
     * Every binding point the pass touches is saved and restored, so the draw
     * path may establish its own inputs in any order.
     */
    public boolean prepare(Matrix4fc view, Matrix4fc projection, int permutation, Vec3 camera) {
        stamp = -1;
        if (failed || !supported() || permutation == 0 || view == null || projection == null || camera == null)
            return false;
        try {
            if (!compile()) return false;
            int[] viewport = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            int width = Math.max(1, viewport[2]), height = Math.max(1, viewport[3]);
            if (texelWidth == 0) {
                texelWidth = Math.max(1, GL11.glGetInteger(NVShadingRateImage.GL_SHADING_RATE_IMAGE_TEXEL_WIDTH_NV));
                texelHeight = Math.max(1, GL11.glGetInteger(NVShadingRateImage.GL_SHADING_RATE_IMAGE_TEXEL_HEIGHT_NV));
            }
            int nextX = (width + texelWidth - 1) / texelWidth, nextY = (height + texelHeight - 1) / texelHeight;
            if (nextX != tilesX || nextY != tilesY) allocate(nextX, nextY);
            if (tilesX <= 0 || tilesY <= 0) return false;

            int[] points = {ParticleBuffers.PARTICLE_BB_WRITE, ParticleBuffers.EMITTER_BB,
                    ParticleBuffers.SORTWRITE_BINDING, INDEX_BINDING};
            int[] saved = new int[points.length];
            for (int i = 0; i < points.length; i++)
                saved[i] = GL30.glGetIntegeri(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, points[i]);
            int savedStorage = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
            int savedProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            int[] savedImage = new int[IMAGE_STATE.length];
            for (int i = 0; i < IMAGE_STATE.length; i++)
                savedImage[i] = GL30.glGetIntegeri(IMAGE_STATE[i], 0);
            try {
                var gpu = ParticleBuffers.INSTANCE;
                GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER, indexBuffer);
                GpuReplayCommands.clearBufferData(GL43.GL_SHADER_STORAGE_BUFFER, GL30.GL_R32UI,
                        GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, new int[] {0xFFFFFFFF});
                GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, INDEX_BINDING, indexBuffer);
                gpu.bindNewestPool(ParticleBuffers.PARTICLE_BB_WRITE);
                gpu.bindEmitters(ParticleBuffers.EMITTER_BB);
                gpu.bindSort(ParticleBuffers.SORTWRITE_BINDING, permutation);

                GpuBindings.program(fill);
                setIntUniform(fill, "uMetaSlot", gpu.metaSlotIndex());
                setMat4Uniform(fill, "uView", view);
                setMat4Uniform(fill, "uProjection", projection);
                setFloatUniform(fill, "uCamPos", (float) camera.x, (float) camera.y, (float) camera.z);
                uniform2f(fill, loc(fill, "uViewport"), width, height);
                uniform2i(fill, loc(fill, "uTiles"), tilesX, tilesY);
                setFloatUniform(fill, "uFinePixels", FINE_PIXELS);
                setFloatUniform(fill, "uMidPixels", MID_PIXELS);
                GpuReplayCommands.dispatchCompute(INDEX_GROUPS, 1, 1);
                GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);

                GpuBindings.program(convert);
                uniform2i(convert, loc(convert, "uTiles"), tilesX, tilesY);
                GL42.glBindImageTexture(0, rateImage, 0, false, 0, GL15.GL_READ_WRITE, GL30.GL_R8UI);
                GpuReplayCommands.dispatchCompute((tilesX + 7) / 8, (tilesY + 7) / 8, 1);
                GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                NVShadingRateImage.glShadingRateImageBarrierNV(true);
            } finally {
                GL42.glBindImageTexture(0, savedImage[0], savedImage[1], savedImage[2] != 0, savedImage[3],
                        savedImage[4], savedImage[5]);
                for (int i = 0; i < points.length; i++)
                    GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, points[i], saved[i]);
                GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, savedStorage);
                // The raw restore above invalidates the logical binding cache.
                GpuBindings.invalidate();
                GpuBindings.program(savedProgram);
            }
            stamp = ClientGpuScene.INSTANCE.renderFrameToken();
            return true;
        } catch (RuntimeException | LinkageError failure) {
            // A driver that exposes the extension but rejects a call must never
            // break the frame; the segments keep rendering at 1x1.
            failed = true;
            stamp = -1;
            org.slf4j.LoggerFactory.getLogger("createmanaindustry")
                    .warn("[particles] MODEL shading-rate image disabled: {}", failure.toString());
            return false;
        }
    }

    /** Scopes the shading rate to the draws that follow, until {@link #end()}. */
    public void begin() {
        if (open) throw new IllegalStateException("MODEL shading-rate scope is already open");
        if (failed || !active()) return;
        previousEnable = GL11.glIsEnabled(NVShadingRateImage.GL_SHADING_RATE_IMAGE_NV);
        previousImage = GL11.glGetInteger(NVShadingRateImage.GL_SHADING_RATE_IMAGE_BINDING_NV);
        NVShadingRateImage.glShadingRateImagePaletteNV(0, 0, PALETTE);
        GL11.glEnable(NVShadingRateImage.GL_SHADING_RATE_IMAGE_NV);
        NVShadingRateImage.glBindShadingRateImageNV(rateImage);
        open = true;
    }

    public void end() {
        if (!open) return;
        open = false;
        NVShadingRateImage.glBindShadingRateImageNV(previousImage);
        if (!previousEnable) GL11.glDisable(NVShadingRateImage.GL_SHADING_RATE_IMAGE_NV);
    }

    private boolean compile() {
        String fillSource = ParticlePrograms.loadParticlePlain("model_shading_rate.comp");
        String convertSource = ParticlePrograms.loadParticlePlain("model_shading_rate_convert.comp");
        if (fillSource.isEmpty() || convertSource.isEmpty()) return false;
        if (fill != 0 && fillSource.equals(this.fillSource) && convertSource.equals(this.convertSource)) return true;
        releasePrograms();
        String prelude = "#version 450 core\n" + ParticlePrograms.commonPrelude();
        fill = GpuShaderCompiler.compute("ModelShadingRate", prelude + fillSource);
        convert = GpuShaderCompiler.compute("ModelShadingRateConvert", prelude + convertSource);
        this.fillSource = fillSource;
        this.convertSource = convertSource;
        return fill != 0 && convert != 0;
    }

    /** Direct-state allocation: no global texture or buffer binding is disturbed. */
    private void allocate(int nextX, int nextY) {
        releaseTargets();
        tilesX = nextX;
        tilesY = nextY;
        indexBuffer = GL45.glCreateBuffers();
        GL45.glNamedBufferData(indexBuffer, (long) tilesX * tilesY * 4L, GL15.GL_DYNAMIC_DRAW);
        rateImage = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        GL45.glTextureStorage2D(rateImage, 1, GL30.GL_R8UI, tilesX, tilesY);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL45.glTextureParameteri(rateImage, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
    }

    private void releasePrograms() {
        for (int program : new int[] {fill, convert}) {
            if (program != 0) {
                GpuUniforms.clearUniformProgram(program);
                GpuPrograms.delete(program);
            }
        }
        fill = convert = 0;
        fillSource = convertSource = null;
    }

    private void releaseTargets() {
        if (indexBuffer != 0) {
            GpuBufferNames.delete(indexBuffer);
            indexBuffer = 0;
        }
        if (rateImage != 0) {
            GpuObjectNames.deleteTexture(rateImage);
            rateImage = 0;
        }
    }

    @Override
    public void close() {
        releasePrograms();
        releaseTargets();
        tilesX = tilesY = 0;
        stamp = -1;
    }
}
