package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;

/** Correct the allay tile once at atlas creation. The other tiles retain native filtering. */
public final class AllayMipmaps {
    private AllayMipmaps() {}

    public static void generate(int texture, ByteBuffer pixels) {
        GL45.glGenerateTextureMipmap(texture);
        var tile = ParticleAtlasLayout.model(0);
        var mip = ByteBuffer.allocateDirect(tile.width() * tile.height() * 4);
        // Read only the small generated levels. Preserve driver rounding of alpha exactly,
        // including on cutout thresholds; never bind the atlas to a texture unit.
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] keys = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH,
                GL11.GL_PACK_SKIP_PIXELS, GL11.GL_PACK_SKIP_ROWS,
                GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES};
        int[] saved = new int[keys.length];
        for (int i = 0; i < keys.length; i++) saved[i] = GL11.glGetInteger(keys[i]);
        try (var unpack = ParticleGLUtil.clientUploadScope()) {
            GpuBindings.bind(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int key : keys) GL11.glPixelStorei(key, key == GL11.GL_PACK_ALIGNMENT ? 1 : 0);
            for (int level = 1; level <= ParticleAtlasLayout.ALLAY_MAX_MIP; level++) {
                int x = tile.x() >> level, y = tile.y() >> level;
                int w = tile.width() >> level, h = tile.height() >> level;
                GL45.glGetTextureSubImage(texture, level, x, y, 0, w, h, 1,
                        GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, mip);
                weightRgb(pixels, mip, level);
                GL45.glTextureSubImage2D(texture, level, x, y, w, h,
                        GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, mip);
            }
        } finally {
            GpuBindings.bind(GL21.GL_PIXEL_PACK_BUFFER, pack);
            for (int i = 0; i < keys.length; i++) GL11.glPixelStorei(keys[i], saved[i]);
        }
    }

    // Sample level zero directly so quantization doesn't accumulate across levels.
    static void weightRgb(ByteBuffer base, ByteBuffer mip, int level) {
        var tile = ParticleAtlasLayout.model(0);
        int step = 1 << level, width = tile.width() / step;
        for (int y = 0; y < tile.height() / step; y++) {
            for (int x = 0; x < width; x++) {
                int r = 0, g = 0, b = 0, sum = 0;
                for (int j = 0; j < step; j++) {
                    int row = (tile.y() + y * step + j) * ParticleAtlasLayout.ALLAY_WIDTH;
                    int at = base.position() + (row + tile.x() + x * step) * 4;
                    for (int i = 0; i < step; i++, at += 4) {
                        int a = base.get(at + 3) & 255;
                        sum += a;
                        r += a * (base.get(at) & 255);
                        g += a * (base.get(at + 1) & 255);
                        b += a * (base.get(at + 2) & 255);
                    }
                }
                if (sum == 0) continue;
                int out = (y * width + x) * 4;
                mip.put(out, (byte) ((r + sum / 2) / sum));
                mip.put(out + 1, (byte) ((g + sum / 2) / sum));
                mip.put(out + 2, (byte) ((b + sum / 2) / sum));
            }
        }
    }
}
