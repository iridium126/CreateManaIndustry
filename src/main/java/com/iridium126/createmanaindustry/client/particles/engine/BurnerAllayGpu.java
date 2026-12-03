package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL41;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;

/** Draws visible burner allays as one instanced body pass and one wing pass. */
@EventBusSubscriber(modid = CreateManaIndustry.MODID, value = Dist.CLIENT)
public final class BurnerAllayGpu {
    private static final BurnerAllayGpu INSTANCE = new BurnerAllayGpu();
    private static final ResourceLocation TEXTURE = ResourceLocation.withDefaultNamespace("textures/entity/allay/allay.png");
    private static final int FLOATS = 20;
    private static final int LIMIT = 8192;

    private FloatBuffer rows;
    private long frame = Long.MIN_VALUE;
    private int count;
    private int program, vao, modelBuffer, indices, instances, texture;
    private GpuShaderCompiler.Compilation compilation;
    private boolean failed;

    private BurnerAllayGpu() {}

    public static boolean submit(Matrix4f model, float ageTicks, float dancePhase, float spin) {
        var scene = ClientGpuScene.INSTANCE;
        if (!scene.primaryLevelFrame() || RiftRenderFrame.auxiliary()
                || CreateManaIndustry.IRIS_ACTIVE && net.irisshaders.iris.shadows.ShadowRenderingState.areShadowsCurrentlyBeingRendered()
                || !ClientConfig.particleEnabled || !ParticleRuntime.INSTANCE.available()) return false;
        var gpu = INSTANCE;
        long frame = scene.renderFrameToken();
        if (gpu.frame != frame) {
            gpu.frame = frame;
            gpu.count = 0;
            if (gpu.rows != null) gpu.rows.clear();
        }
        if (gpu.count >= LIMIT || !gpu.ready()) return false;
        if ((gpu.count + 1) * FLOATS > gpu.rows.capacity()) {
            var larger = BufferUtils.createFloatBuffer(2 * gpu.rows.capacity());
            gpu.rows.flip();
            larger.put(gpu.rows);
            gpu.rows = larger;
        }
        model.get(gpu.rows.position(), gpu.rows);
        gpu.rows.position(gpu.rows.position() + 16);
        gpu.rows.put(ageTicks / 20.0f).put(dancePhase).put(spin).put(0);
        gpu.count++;
        return true;
    }

    private boolean ready() {
        if (failed) return false;
        if (program != 0) return true;
        try {
            if (compilation == null) {
                compilation = GpuShaderCompiler.beginGraphics("burner allay", source("burner_allay.vsh"), source("burner_allay.fsh"));
            }
            if (!compilation.poll()) return false;
            program = compilation.take();
            compilation.close();
            compilation = null;
            vao = GL45.glCreateVertexArrays();
            modelBuffer = GL45.glCreateBuffers();
            indices = GL45.glCreateBuffers();
            instances = GL45.glCreateBuffers();
            if (vao == 0 || modelBuffer == 0 || indices == 0 || instances == 0)
                throw new IllegalStateException("GPU burner mesh allocation failed");
            GL45.glNamedBufferData(modelBuffer, AllayModelGeometry.VERTICES, GL15.GL_STATIC_DRAW);
            GL45.glNamedBufferData(indices, AllayModelGeometry.INDICES, GL15.GL_STATIC_DRAW);
            GL45.glVertexArrayElementBuffer(vao, indices);
            GL45.glVertexArrayVertexBuffer(vao, 0, modelBuffer, 0, AllayModelGeometry.VERTEX_FLOATS * Float.BYTES);
            attribute(0, 0, 3, 0);
            attribute(1, 0, 2, 3);
            attribute(2, 0, 1, 5);
            GL45.glVertexArrayVertexBuffer(vao, 1, instances, 0, FLOATS * Float.BYTES);
            GL45.glVertexArrayBindingDivisor(vao, 1, 1);
            for (int column = 0; column < 4; column++) attribute(3 + column, 1, 4, column * 4);
            attribute(7, 1, 3, 16);
            texture = Minecraft.getInstance().getTextureManager().getTexture(TEXTURE).getId();
            rows = BufferUtils.createFloatBuffer(64 * FLOATS);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            close();
            failed = true;
            CreateManaIndustry.LOGGER.warn("GPU burner allay initialization failed", failure);
            return false;
        }
    }

    private static String source(String name) {
        return "#version 450 core\n" + ParticlePrograms.loadParticlePlain(name);
    }

    private void attribute(int index, int binding, int components, int floatOffset) {
        GL45.glEnableVertexArrayAttrib(vao, index);
        GL45.glVertexArrayAttribFormat(vao, index, components, GL11.GL_FLOAT, false, floatOffset * Float.BYTES);
        GL45.glVertexArrayAttribBinding(vao, index, binding);
    }

    @SubscribeEvent
    public static void render(RenderLevelStageEvent event) {
        var gpu = INSTANCE;
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES || gpu.count == 0
                || !ClientGpuScene.INSTANCE.primaryLevelFrame() || RiftRenderFrame.auxiliary()
                || gpu.frame != ClientGpuScene.INSTANCE.renderFrameToken()) return;
        try {
            gpu.draw(event.getProjectionMatrix());
        } catch (RuntimeException | LinkageError failure) {
            gpu.close();
            gpu.failed = true;
            CreateManaIndustry.LOGGER.warn("GPU burner allay rendering failed", failure);
        } finally {
            gpu.count = 0;
            if (gpu.rows != null) gpu.rows.clear();
        }
    }

    private void draw(Matrix4f projection) {
        var viewProjection = new Matrix4f(projection).mul(RenderSystem.getModelViewMatrix());
        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND), depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE), mask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int srcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), dstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), dstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        try (var stack = MemoryStack.stackPush(); var textureState = new GpuTexture2DState(0)) {
            rows.flip();
            GL45.glNamedBufferData(instances, rows, GL15.GL_STREAM_DRAW);
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            GpuTexture2DState.bind(0, texture);
            GL41.glProgramUniform1i(program, GL20.glGetUniformLocation(program, "uAllay"), 0);
            GL41.glProgramUniformMatrix4fv(program, GL20.glGetUniformLocation(program, "uViewProjection"),
                    false, viewProjection.get(stack.mallocFloat(16)));
            var fog = RenderSystem.getShaderFogColor();
            GL41.glProgramUniform4f(program, GL20.glGetUniformLocation(program, "uFogColor"), fog[0], fog[1], fog[2], fog[3]);
            GL41.glProgramUniform2f(program, GL20.glGetUniformLocation(program, "uFogRange"),
                    RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd());
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glDepthMask(true);
            GL11.glDisable(GL11.GL_BLEND);
            GL31.glDrawElementsInstanced(GL11.GL_TRIANGLES, AllayModelGeometry.BODY_OPAQUE_INDEX_COUNT,
                    GL11.GL_UNSIGNED_INT, 0, count);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDepthMask(false);
            GL31.glDrawElementsInstanced(GL11.GL_TRIANGLES, AllayModelGeometry.INDICES.length - AllayModelGeometry.OPAQUE_INDEX_COUNT,
                    GL11.GL_UNSIGNED_INT, (long) AllayModelGeometry.OPAQUE_INDEX_COUNT * Integer.BYTES, count);
        } finally {
            GL30.glBindVertexArray(previousVao);
            GL20.glUseProgram(previousProgram);
            GL11.glDepthMask(mask);
            GL14.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            restore(GL11.GL_BLEND, blend);
            restore(GL11.GL_DEPTH_TEST, depth);
            restore(GL11.GL_CULL_FACE, cull);
        }
    }

    private static void restore(int state, boolean enabled) {
        if (enabled) GL11.glEnable(state);
        else GL11.glDisable(state);
    }

    public static void reset() {
        INSTANCE.close();
        INSTANCE.failed = false;
    }

    private void close() {
        if (compilation != null) compilation.close();
        compilation = null;
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        for (int buffer : new int[] {modelBuffer, indices, instances}) if (buffer != 0) GpuBufferNames.delete(buffer);
        if (program != 0) GpuPrograms.delete(program);
        program = vao = modelBuffer = indices = instances = texture = count = 0;
        rows = null;
    }
}
