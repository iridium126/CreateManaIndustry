package com.iridium126.createmanaindustry.client.render.amethystthruster;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.GpuCapabilities;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectState;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.system.MemoryStack;

/** Render-thread owner of the optional plume pass and its scene depth input. */
public final class AmethystThrusterPlumes implements AutoCloseable {
    private final AmethystPlumeBatch batch = new AmethystPlumeBatch();
    private final Matrix4f viewProjection = new Matrix4f();
    private AmethystPlumeSources sources;
    private AmethystPlumeGpu gpu;
    private ClientLevel clockLevel;
    private long clockStart;
    private long previousTick;
    private boolean failed;

    public void render(RenderLevelStageEvent event) {
        if (!CreateManaIndustry.SABLE_ACTIVE || !ClientConfig.particleEnabled || failed) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !GpuCapabilities.current().openGl45()) return;
        var target = mc.getMainRenderTarget();
        int sceneDepth = target.getDepthTextureId();
        if (target.viewWidth != target.width || target.viewHeight != target.height || sceneDepth <= 0) return;

        batch.clear();
        viewProjection.set(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        try {
            if (sources == null) sources = new AmethystPlumeSources();
            sources.collect(level, event.getCamera().getPosition(), partial, viewProjection, batch);
            int count = batch.size();
            if (count == 0 && StormLocalLights.capacity() == 0) return;

            var amount = mc.options.particles().get();
            int steps = switch (amount) {
                case ALL -> 32;
                case DECREASED -> 24;
                case MINIMAL -> 16;
            };
            int sparks = switch (amount) {
                case ALL -> AmethystPlumeGpu.SPARKS_PER_PLUME;
                case DECREASED -> 12;
                case MINIMAL -> 4;
            };
            try (var ignored = new WorldEffectState(); MemoryStack stack = MemoryStack.stackPush()) {
                if (gpu == null) {
                    gpu = new AmethystPlumeGpu(GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/amethystthruster/"));
                }
                var rows = batch.write(stack.mallocFloat((count + StormLocalLights.capacity())
                        * AmethystPlumeGpu.WORDS_PER_PLUME), steps, sparks);
                rows.position(rows.limit()).limit(rows.capacity());
                int extra = StormLocalLights.append(rows,level,event.getCamera().getPosition(),partial,sparks);
                if (count + extra == 0) return;
                gpu.upload(rows.flip(), count + extra);
                target.bindWrite(true);
                RenderSystem.disableDepthTest();
                RenderSystem.depthMask(false);
                RenderSystem.disableCull();
                RenderSystem.enableBlend();
                RenderSystem.colorMask(true, true, true, true);
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
                // This pass only writes color. Publish the completed depth attachment for sampling.
                org.lwjgl.opengl.GL45.glTextureBarrier();
                gpu.draw(viewProjection, elapsed(level, partial), count, sceneDepth, extra);
            }
        } catch (RuntimeException | LinkageError failure) {
            close();
            failed = true;
            CreateManaIndustry.LOGGER.warn("Amethyst thruster plume rendering is unavailable until the next resource reload", failure);
        }
    }

    private float elapsed(ClientLevel level, float partial) {
        long tick = level.getGameTime();
        if (clockLevel != level || tick < previousTick) {
            clockLevel = level;
            clockStart = tick;
        }
        previousTick = tick;
        return (float) (Math.max(0.0, tick - clockStart + (double) partial) / 20.0);
    }

    public void resetWorld() {
        batch.clear();
        StormLocalLights.clear();
        clockLevel = null;
        if (gpu != null) gpu.releaseDepth();
    }

    @Override
    public void close() {
        resetWorld();
        if (gpu != null) {
            gpu.close();
            gpu = null;
        }
        failed = false;
    }
}
