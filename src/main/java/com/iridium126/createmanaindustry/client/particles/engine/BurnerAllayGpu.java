package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame;
import com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.client.gpu.state.GpuTextureBufferState;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerRenderer;
import com.iridium126.createmanaindustry.content.burner.RenderedAllay;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4fc;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;

/** Render-only MODEL instances and their combined indirect draw commands. */
public final class BurnerAllayGpu {
    public static final BurnerAllayGpu INSTANCE = new BurnerAllayGpu();
    public static final int INSTANCE_ATTRIBUTE = 15;
    // Java renderer only. Continue the Iris TBO reservation after dome poses.
    public static final int TEXTURE_UNIT = GpuResourceConstants.SAMPLER_DOME_KEYS + 1;
    public static final int INSTANCE_FLOATS = 20;
    private static final int LIMIT = 8192;
    private static final int STRIDE = ParticleBuffers.INDIRECT_STRIDE;
    private static final int COMMAND_COUNT = 5;

    private FloatBuffer rows;
    private final ArrayList<RenderedAllay> fallbackModels = new ArrayList<>();
    private final GpuTextureBufferState textureState = new GpuTextureBufferState(TEXTURE_UNIT, 1);
    private long frame = Long.MIN_VALUE;
    private int count;
    private int data, texture, indirect;
    private int preparedSource = -1;
    private boolean failed;

    private BurnerAllayGpu() {}

    public static boolean submit(Matrix4fc pose, RenderedAllay allay, float ageTicks, float partialTicks, int overlay) {
        var scene = ClientGpuScene.INSTANCE;
        if (!scene.acceptsBurnerModels() || RiftRenderFrame.auxiliary()
                || CreateManaIndustry.IRIS_ACTIVE && net.irisshaders.iris.shadows.ShadowRenderingState.areShadowsCurrentlyBeingRendered())
            return false;
        var batch = INSTANCE;
        batch.begin(scene.renderFrameToken());
        if (batch.failed || batch.count == LIMIT) return false;
        try {
            ParticleAtlas.ALLAY.ensureLoaded();
            if (!ParticleAtlas.ALLAY.ready()) return false;
            batch.ensureBuffers();
            batch.add(pose, ageTicks / 20f, allay.dancePhase(), allay.getSpinningProgress(partialTicks));
            batch.rows.put(batch.rows.position() - 1, Float.intBitsToFloat(overlay));
            batch.fallbackModels.add(allay);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            batch.disable(failure);
            return false;
        }
    }

    public void begin(long token) {
        if (frame == token) return;
        frame = token;
        clearFrame();
    }

    private void clearFrame() {
        count = 0;
        preparedSource = -1;
        fallbackModels.clear();
        if (rows != null) rows.clear();
    }

    public boolean pending(long token) {
        return frame == token && count > 0 && !failed;
    }

    public void add(Matrix4fc pose, float age, float dancePhase, float spin) {
        if (rows == null) rows = BufferUtils.createFloatBuffer(64 * INSTANCE_FLOATS);
        if (rows.remaining() < INSTANCE_FLOATS) {
            var larger = BufferUtils.createFloatBuffer(rows.capacity() * 2);
            rows.flip();
            larger.put(rows);
            rows = larger;
        }
        pose.get(rows.position(), rows);
        rows.position(rows.position() + 16);
        rows.put(age).put(dancePhase).put(spin).put(0f);
        count++;
        preparedSource = -1;
    }

    private void ensureBuffers() {
        if (indirect != 0) return;
        data = GL45.glCreateBuffers();
        indirect = GL45.glCreateBuffers();
        texture = GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
        if (data == 0 || indirect == 0 || texture == 0)
            throw new IllegalStateException("Anchored MODEL buffer allocation failed");
        GL45.glNamedBufferData(data, (long) INSTANCE_FLOATS * Float.BYTES, GL15.GL_STREAM_DRAW);
        GL45.glTextureBuffer(texture, GL30.GL_RGBA32F, data);
    }

    /** Source is the displayed particle command buffer, or zero for a cage-only frame. */
    public boolean prepare(long token, int source) {
        if (!pending(token)) return false;
        if (preparedSource == source) return true;
        try (var stack = MemoryStack.stackPush()) {
            ensureBuffers();
            rows.flip();
            try {
                GL45.glNamedBufferData(data, rows, GL15.GL_STREAM_DRAW);
            } finally {
                rows.position(rows.limit()).limit(rows.capacity());
            }
            var commands = stack.callocInt(COMMAND_COUNT * STRIDE / Integer.BYTES);
            writeCommand(commands, 1, AllayModelGeometry.BODY_OPAQUE_INDEX_COUNT, 0);
            writeCommand(commands, 4, AllayModelGeometry.INDICES.length - AllayModelGeometry.OPAQUE_INDEX_COUNT,
                    AllayModelGeometry.OPAQUE_INDEX_COUNT);
            GL45.glNamedBufferData(indirect, commands, GL15.GL_STREAM_DRAW);
            if (source > 0) {
                GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
                copyCommand(source, 2, 0);
                copyCommand(source, 3, 2);
                copyCommand(source, 4, 3);
            }
            preparedSource = source;
            return true;
        } catch (RuntimeException | LinkageError failure) {
            disable(failure);
            return false;
        }
    }

    private void writeCommand(IntBuffer commands, int command, int indices, int firstIndex) {
        int word = command * STRIDE / Integer.BYTES;
        // Instanced attribute fetch includes baseInstance, whereas gl_InstanceID
        // starts at zero. The ordinary particle commands all use baseInstance 0.
        commands.put(word, indices).put(word + 1, count).put(word + 2, firstIndex).put(word + 4, 1);
    }

    private void copyCommand(int source, int from, int to) {
        GL45.glCopyNamedBufferSubData(source, indirect, (long) from * STRIDE, (long) to * STRIDE, STRIDE);
    }

    public static void setSampler(int program) {
        GpuUniforms.sampler(program, "cmi_AnchoredAllays", TEXTURE_UNIT);
    }

    public void captureTextureBinding() { textureState.capture(); }
    public void restoreTextureBinding() { textureState.restore(); }

    // Combined command layout: 0 cutout, 1 anchored body, 2 held item, 3 ghost, 4 anchored ghost.
    public void drawAll() { draw(0, COMMAND_COUNT); }
    public void drawBody() { draw(0, 2); }
    public void drawGhost() { draw(3, 2); }
    /** Cutout + anchored body + held item (commands 0..2): the span the MODEL shading rate scopes on the self-drawn path. */
    public void drawCutoutAndCarrier() { draw(0, 3); }

    private void draw(int offset, int commands) {
        try {
            GpuBindings.texture(TEXTURE_UNIT, GL31.GL_TEXTURE_BUFFER, texture);
            GpuBindings.bind(GL40.GL_DRAW_INDIRECT_BUFFER, indirect);
            GpuBindings.prepareStorage();
            ParticleDiagnostics.INSTANCE.drawCall();
            GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, (long) offset * STRIDE, commands, STRIDE);
        } catch (RuntimeException | LinkageError failure) {
            disable(failure);
            throw failure;
        }
    }

    public void finishFrame(long token, Matrix4fc view) {
        if (frame != token) return;
        try {
            if (!failed || fallbackModels.isEmpty()) return;
            var modelView = RenderSystem.getModelViewStack();
            modelView.pushMatrix().set(view);
            RenderSystem.applyModelViewMatrix();
            try {
                var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
                var vertices = buffers.getBuffer(AllayBurnerRenderer.ALLAY_RENDER_TYPE);
                var pose = new PoseStack();
                for (int i = 0; i < fallbackModels.size(); i++) {
                    int row = i * INSTANCE_FLOATS;
                    var transform = pose.last().pose().set(row, rows);
                    float scale = (float) Math.sqrt(transform.m00() * transform.m00()
                            + transform.m01() * transform.m01() + transform.m02() * transform.m02());
                    pose.last().normal().set(transform).invert().transpose().scale(scale);
                    AllayBurnerRenderer.drawVanilla(pose, vertices, fallbackModels.get(i), rows.get(row + 16) * 20f,
                            Float.floatToRawIntBits(rows.get(row + 19)));
                }
                buffers.endBatch(AllayBurnerRenderer.ALLAY_RENDER_TYPE);
            } finally {
                modelView.popMatrix();
                RenderSystem.applyModelViewMatrix();
            }
        } catch (RuntimeException | LinkageError failure) {
            CreateManaIndustry.LOGGER.warn("Burner MODEL fallback drawing failed", failure);
        } finally {
            clearFrame();
        }
    }

    private void disable(Throwable failure) {
        freeBuffers();
        failed = true;
        CreateManaIndustry.LOGGER.warn("Anchored MODEL rendering unavailable", failure);
    }

    public static void reset() {
        INSTANCE.freeBuffers();
        INSTANCE.clearFrame();
        INSTANCE.frame = Long.MIN_VALUE;
        INSTANCE.failed = false;
    }

    private void freeBuffers() {
        if (texture != 0) GpuObjectNames.deleteTexture(texture);
        if (data != 0) GpuBufferNames.delete(data);
        if (indirect != 0) GpuBufferNames.delete(indirect);
        texture = data = indirect = 0;
        preparedSource = -1;
    }
}
