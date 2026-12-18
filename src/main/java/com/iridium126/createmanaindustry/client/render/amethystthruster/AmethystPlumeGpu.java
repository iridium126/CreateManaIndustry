package com.iridium126.createmanaindustry.client.render.amethystthruster;

import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.FloatBuffer;
import java.util.function.Function;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;

/** Two bounded GPU draws over one shared, camera-relative emitter upload. */
public final class AmethystPlumeGpu implements AutoCloseable {
    public static final int MAX_PLUMES = 24;
    public static final int SPARKS_PER_PLUME = 24;
    public static final int WORDS_PER_PLUME = 16;
    public static final float LENGTH = 4.0f;
    public static final float RADIUS = 0.80f;

    private static final class Program implements AutoCloseable {
        final int id;
        final int viewProjection;
        final int inverseViewProjection;
        final int time;

        Program(Function<String, String> shaders, String name) {
            id = GpuShaderCompiler.graphics("amethyst plume " + name, shaders.apply(name + ".vsh"),
                    shaders.apply(name + ".fsh"));
            viewProjection = GL20.glGetUniformLocation(id, "uViewProjection");
            inverseViewProjection = GL20.glGetUniformLocation(id, "uInverseViewProjection");
            time = GL20.glGetUniformLocation(id, "uTime");
        }

        void uniforms(FloatBuffer vp, FloatBuffer inverse, float elapsed) {
            GL45.glProgramUniformMatrix4fv(id, viewProjection, false, vp);
            if (inverseViewProjection >= 0) {
                GL45.glProgramUniformMatrix4fv(id, inverseViewProjection, false, inverse);
            }
            GL45.glProgramUniform1f(id, time, elapsed);
        }

        @Override
        public void close() {
            GpuShaderCompiler.forget(id);
            GpuBindings.forgetProgram(id);
            GL20.glDeleteProgram(id);
        }
    }

    private Program volume;
    private Program sparks;
    private int vao;
    private int emitters;
    private int depthCopy;
    private int depthWidth;
    private int depthHeight;
    private int depthFormat;

    public AmethystPlumeGpu(Function<String, String> shaders) {
        try {
            volume = new Program(shaders, "volume");
            sparks = new Program(shaders, "sparks");
            vao = GL45.glCreateVertexArrays();
            emitters = GL45.glCreateBuffers();
            if (vao == 0 || emitters == 0) {
                throw new IllegalStateException("Unable to allocate plume GPU buffers");
            }
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    public boolean copySceneDepth(int framebuffer, int source, int width, int height) {
        if (width <= 0 || height <= 0 || framebuffer <= 0 || !GL11.glIsTexture(source)
                || GL45.glGetNamedFramebufferAttachmentParameteri(framebuffer, GL30.GL_DEPTH_ATTACHMENT,
                        GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) != source
                || GL45.glGetTextureLevelParameteri(source, 0, GL11.GL_TEXTURE_WIDTH) != width
                || GL45.glGetTextureLevelParameteri(source, 0, GL11.GL_TEXTURE_HEIGHT) != height
                || GL45.glGetTextureLevelParameteri(source, 0, GL32.GL_TEXTURE_SAMPLES) != 0) {
            return false;
        }
        int sourceFormat = GL45.glGetTextureLevelParameteri(source, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        // Vanilla allocates with unsized GL_DEPTH_COMPONENT. Copy through the depth attachment
        // in that case, so drivers can convert their chosen storage into the sized snapshot.
        boolean unsized = sourceFormat == GL11.GL_DEPTH_COMPONENT;
        int format = unsized ? GL30.GL_DEPTH_COMPONENT32F : sourceFormat;
        if (format != GL14.GL_DEPTH_COMPONENT16 && format != GL14.GL_DEPTH_COMPONENT24
                && format != GL14.GL_DEPTH_COMPONENT32 && format != GL30.GL_DEPTH_COMPONENT32F
                && format != GL30.GL_DEPTH24_STENCIL8 && format != GL30.GL_DEPTH32F_STENCIL8) {
            return false;
        }
        if (depthCopy == 0 || depthWidth != width || depthHeight != height || depthFormat != format) {
            releaseDepth();
            depthCopy = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
            if (depthCopy == 0) return false;
            GL45.glTextureStorage2D(depthCopy, 1, format, width, height);
            GL45.glTextureParameteri(depthCopy, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL45.glTextureParameteri(depthCopy, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            if (GL45.glGetTextureLevelParameteri(depthCopy, 0, GL11.GL_TEXTURE_WIDTH) != width) {
                releaseDepth();
                return false;
            }
            depthWidth = width;
            depthHeight = height;
            depthFormat = format;
        }
        if (unsized) {
            int readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
            try {
                GL45.glCopyTextureSubImage2D(depthCopy, 0, 0, 0, 0, 0, width, height);
            } finally {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
            }
        } else {
            GL43.glCopyImageSubData(source, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                    depthCopy, GL11.GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
        }
        return true;
    }

    public void upload(FloatBuffer batch, int count) {
        if (count < 1 || count > MAX_PLUMES + 256 || batch.remaining() != count * WORDS_PER_PLUME) {
            throw new IllegalArgumentException("Invalid amethyst plume batch");
        }
        GL45.glNamedBufferData(emitters, batch, GL31.GL_STREAM_DRAW);
    }

    /** Caller scopes blend, depth, texture, VAO and program state. */
    public void draw(Matrix4fc viewProjection, float elapsed, int count) {
        draw(viewProjection, elapsed, count, depthCopy);
    }

    public void draw(Matrix4fc viewProjection, float elapsed, int count, int sceneDepth) {
        draw(viewProjection,elapsed,count,sceneDepth,0);
    }

    public void draw(Matrix4fc viewProjection, float elapsed, int count, int sceneDepth, int extra) {
        if (count + extra == 0) return;
        if (sceneDepth == 0) throw new IllegalStateException("Missing plume scene depth");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer vp = viewProjection.get(stack.mallocFloat(16));
            FloatBuffer inverse = new Matrix4f(viewProjection).invert().get(stack.mallocFloat(16));
            int previous = GL30.glGetIntegeri(GL43.GL_SHADER_STORAGE_BUFFER_BINDING, 0);
            long start = previous == 0 ? 0 : GL32.glGetInteger64i(GL43.GL_SHADER_STORAGE_BUFFER_START, 0);
            long size = previous == 0 ? 0 : GL32.glGetInteger64i(GL43.GL_SHADER_STORAGE_BUFFER_SIZE, 0);
            // Multibind leaves the generic SSBO target untouched.
            GL44.glBindBuffersBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, stack.ints(emitters));
            try {
                drawBound(vp, inverse, elapsed, count, sceneDepth, extra);
            } finally {
                if (size > 0) {
                    GL44.glBindBuffersRange(GL43.GL_SHADER_STORAGE_BUFFER, 0,
                            stack.ints(previous), stack.pointers(start), stack.pointers(size));
                } else {
                    GL44.glBindBuffersBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, stack.ints(previous));
                }
            }
        }
    }

    private void drawBound(FloatBuffer vp, FloatBuffer inverse, float elapsed, int count, int sceneDepth, int extra) {
        GL45.glBindTextureUnit(0, sceneDepth);
        GL33.glBindSampler(0, 0);
        GL30.glBindVertexArray(vao);
        RenderSystem.blendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_ONE);
        volume.uniforms(vp, inverse, elapsed);
        GpuBindings.program(volume.id);
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, count);

        RenderSystem.blendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE);
        sparks.uniforms(vp, inverse, elapsed);
        GpuBindings.program(sparks.id);
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, (count + extra) * SPARKS_PER_PLUME);
    }

    public void releaseDepth() {
        if (depthCopy != 0) GL11.glDeleteTextures(depthCopy);
        depthCopy = 0;
    }

    @Override
    public void close() {
        releaseDepth();
        if (volume != null) volume.close();
        if (sparks != null) sparks.close();
        if (emitters != 0) GL45.glDeleteBuffers(emitters);
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        volume = sparks = null;
        vao = emitters = 0;
    }
}
