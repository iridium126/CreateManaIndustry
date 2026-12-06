package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** State outside the buffer and blend snapshots used by the MODEL shadow draw. */
final class ModelShadowRasterState implements AutoCloseable {
    private final int[] viewport = new int[4];
    private final int drawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
    private final int readFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
    private final int depthFunction = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
    private final boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
    private final boolean stencil = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);

    ModelShadowRasterState() {
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
    }

    void begin(int resolution) {
        // Iris's shader binds its shadow framebuffer. Raw terrain and
        // compatibility renderers may have changed the GL state independently
        // of the Minecraft cache, so establish the real state too.
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.disableCull();
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        RenderSystem.viewport(0, 0, resolution, resolution);
    }

    @Override
    public void close() {
        // ExtendedShader.clear() binds the main target. Iris is still in its
        // shadow pass and other hooks can use the previous read/draw targets.
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        RenderSystem.depthFunc(depthFunction);
        GL11.glDepthFunc(depthFunction);
        if (scissor) GL11.glEnable(GL11.GL_SCISSOR_TEST);
        if (stencil) GL11.glEnable(GL11.GL_STENCIL_TEST);
    }
}
