package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.render.mist.MistClientHandler;
import org.lwjgl.opengl.*;

/** Integer tile masks and half-resolution fog products owned by CMI. */
final class MistRenderTargets implements AutoCloseable {
    private int tiles, tileBuffer;
    private int[] uploadedMasks = new int[0];
    private int framebuffer, volume, depth, width, height;

    int uploadTiles(MistClientHandler.Coverage coverage) {
        if (java.util.Arrays.equals(uploadedMasks, coverage.masks())) return tiles;
        if (tiles == 0) {
            tiles = GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            tileBuffer = GL45.glCreateBuffers();
        }
        // Orphan previous storage while the previous frame can still be sampling it.
        GL45.glNamedBufferData(tileBuffer, coverage.masks(), GL15.GL_STREAM_DRAW);
        if (uploadedMasks.length != coverage.masks().length) {
            GL45.glTextureBuffer(tiles, GL30.GL_R32UI, tileBuffer);
            uploadedMasks = new int[coverage.masks().length];
        }
        System.arraycopy(coverage.masks(), 0, uploadedMasks, 0, uploadedMasks.length);
        return tiles;
    }

    void bindHalf(int rasterWidth, int rasterHeight) {
        int w = (rasterWidth + 1) / 2, h = (rasterHeight + 1) / 2;
        if (framebuffer == 0 || width != w || height != h) {
            closeHalf();
            width = w;
            height = h;
            framebuffer = GL45.glCreateFramebuffers();
            volume = texture(GL30.GL_RGBA16F, width, height);
            depth = texture(GL30.GL_R32F, width, height);
            GL45.glNamedFramebufferTexture(framebuffer, GL30.GL_COLOR_ATTACHMENT0, volume, 0);
            GL45.glNamedFramebufferTexture(framebuffer, GL30.GL_COLOR_ATTACHMENT1, depth, 0);
            GL45.glNamedFramebufferDrawBuffers(framebuffer, new int[]{GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1});
            if (GL45.glCheckNamedFramebufferStatus(framebuffer, GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
                closeHalf();
                throw new IllegalStateException("Incomplete half-resolution mist framebuffer");
            }
        }
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        GL11.glViewport(0, 0, width, height);
    }

    int volume() { return volume; }
    int depth() { return depth; }

    private static int texture(int format, int width, int height) {
        int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        GL45.glTextureStorage2D(texture, 1, format, width, height);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        return texture;
    }

    private void closeHalf() {
        if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer);
        if (volume != 0) GL11.glDeleteTextures(volume);
        if (depth != 0) GL11.glDeleteTextures(depth);
        framebuffer = volume = depth = width = height = 0;
    }

    @Override
    public void close() {
        closeHalf();
        if (tiles != 0) GL11.glDeleteTextures(tiles);
        if (tileBuffer != 0) GL15.glDeleteBuffers(tileBuffer);
        tiles = tileBuffer = 0;
        uploadedMasks = new int[0];
    }
}
