package com.iridium126.createmanaindustry.client.render.scene;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL45.*;

/** A pixel is an occluder only if its complete source footprint has valid opaque coverage. */
public final class SceneDepthPyramid implements AutoCloseable {
    public static final SceneDepthPyramid INSTANCE = new SceneDepthPyramid(
            () -> GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/particles/").apply("scene_depth_reduce.comp"));
    private final java.util.function.Supplier<String> source;
    private int texture, width, height, levels, program, sourceSampler, pyramidSampler;
    private int sourceLevel, nearInverse, farInverse, farMode, inputExtent, sampleBounds;
    private long frame = -1;

    public SceneDepthPyramid(java.util.function.Supplier<String> source) { this.source = source; }

    public int sampler() { return pyramidSampler; }

    public int build(WorldFrameInputs.Depth source, Matrix4fc projection) {
        if (source == null || !org.lwjgl.opengl.GL.getCapabilities().OpenGL45) return 0;
        if (frame == source.frame()) return texture;
        if (!projection.isFinite() || projection.m23() >= 0 || projection.m33() != 0) return 0;
        var inputs = WorldFrameInputs.INSTANCE;
        float[] bounds = inputs.opaqueWorkBounds();
        if (bounds != null && bounds[0] > bounds[2]) return 0;
        if (program == 0) initialize();
        int w = (source.width() + 1) / 2, h = (source.height() + 1) / 2;
        if (texture == 0 || w != width || h != height) {
            if (texture != 0) glDeleteTextures(texture);
            texture = glCreateTextures(GL_TEXTURE_2D);
            width = w;
            height = h;
            levels = 32 - Integer.numberOfLeadingZeros(Math.max(w, h));
            glTextureStorage2D(texture, levels, GL_R32F, width, height);
        }

        var far = WorldFrameInputs.INSTANCE.far();
        // Separate raster sizes and projections can cover different footprints.
        // Same-grid Voxy targets are the only source used as full-pixel evidence.
        boolean useFar = far != null && far.width() == source.width() && far.height() == source.height()
                && far.projection().isFinite() && far.projection().m23() < 0 && far.projection().m33() == 0;
        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previous = glGetIntegeri(GL_IMAGE_BINDING_NAME, 0);
        int level = glGetIntegeri(GL_IMAGE_BINDING_LEVEL, 0);
        boolean layered = glGetIntegeri(GL_IMAGE_BINDING_LAYERED, 0) != 0;
        int layer = glGetIntegeri(GL_IMAGE_BINDING_LAYER, 0);
        int access = glGetIntegeri(GL_IMAGE_BINDING_ACCESS, 0), format = glGetIntegeri(GL_IMAGE_BINDING_FORMAT, 0);
        if (far != null && far.inSceneDepth() && !useFar) return 0;
        try (var textures = far != null && far.inSceneDepth() ? new GpuTexture2DState(0, 1, 2) : new GpuTexture2DState(0, 1);
             var stack = MemoryStack.stackPush()) {
            glUseProgram(program);
            // Scene attachments may be mutable textures with only level zero allocated.
            glBindSampler(0, sourceSampler);
            glBindSampler(1, sourceSampler);
            glBindTextureUnit(1, useFar ? far.opaque() : 0);
            glProgramUniform2i(program, inputExtent, source.width(), source.height());
            if (bounds == null) glProgramUniform4i(program, sampleBounds, 0, 0, source.width(), source.height());
            else glProgramUniform4i(program, sampleBounds,
                    (int) Math.floor((bounds[0] + 1) * .5 * source.width()) - 8,
                    (int) Math.floor((bounds[1] + 1) * .5 * source.height()) - 8,
                    (int) Math.ceil((bounds[2] + 1) * .5 * source.width()) + 8,
                    (int) Math.ceil((bounds[3] + 1) * .5 * source.height()) + 8);
            glProgramUniformMatrix4fv(program, nearInverse, false, new Matrix4f(projection).invert().get(stack.mallocFloat(16)));
            boolean writtenBack = useFar && far.inSceneDepth();
            glProgramUniform1i(program, farMode, useFar ? (far.zeroToOne() ? 2 : 1) | (writtenBack ? 4 : 0) : 0);
            if (writtenBack) {
                glBindTextureUnit(2, far.translucent());
                glBindSampler(2, sourceSampler);
            }
            if (useFar) glProgramUniformMatrix4fv(program, farInverse, false,
                    new Matrix4f(far.projection()).invert().get(stack.mallocFloat(16)));
            glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
            for (int i = 0; i < levels; i++) {
                if (i == 1) glBindSampler(0, pyramidSampler);
                glBindTextureUnit(0, i == 0 ? source.texture() : texture);
                glProgramUniform1i(program, sourceLevel, i - 1);
                glBindImageTexture(0, texture, i, false, 0, GL_WRITE_ONLY, GL_R32F);
                glDispatchCompute((Math.max(1, width >> i) + 7) / 8, (Math.max(1, height >> i) + 7) / 8, 1);
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
            }
            frame = source.frame();
            WorldFrameInputs.INSTANCE.reducedOpaque();
            return texture;
        } finally {
            glBindImageTexture(0, previous, level, layered, layer, access, format);
            glUseProgram(oldProgram);
        }
    }

    private void initialize() {
        program = GpuShaderCompiler.compute("CMI shared opaque depth", source.get());
        sourceLevel = glGetUniformLocation(program, "sourceLevel");
        nearInverse = glGetUniformLocation(program, "nearInverse");
        farInverse = glGetUniformLocation(program, "farInverse");
        farMode = glGetUniformLocation(program, "farMode");
        inputExtent = glGetUniformLocation(program, "inputExtent");
        sampleBounds = glGetUniformLocation(program, "sampleBounds");
        sourceSampler = createSampler(GL_NEAREST);
        pyramidSampler = createSampler(GL_NEAREST_MIPMAP_NEAREST);
    }

    private static int createSampler(int minFilter) {
        int sampler = glCreateSamplers();
        glSamplerParameteri(sampler, GL_TEXTURE_MIN_FILTER, minFilter);
        glSamplerParameteri(sampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glSamplerParameteri(sampler, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        return sampler;
    }

    @Override
    public void close() {
        if (texture != 0) glDeleteTextures(texture);
        if (sourceSampler != 0) glDeleteSamplers(sourceSampler);
        if (pyramidSampler != 0) glDeleteSamplers(pyramidSampler);
        if (program != 0) GpuPrograms.delete(program);
        program = sourceSampler = pyramidSampler = texture = width = height = levels = 0;
        frame = -1;
    }
}
