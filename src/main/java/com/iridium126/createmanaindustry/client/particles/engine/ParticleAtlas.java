package com.iridium126.createmanaindustry.client.particles.engine;
import com.iridium126.createmanaindustry.client.particles.interaction.CombatSpecs;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.iridium126.createmanaindustry.CreateManaIndustry;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL45;
import com.iridium126.createmanaindustry.client.gpu.state.GpuGlErrors;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/**
 * Self-hosted sprite atlas for textured (ALPHA/OPAQUE) particles, assembled on
 * the render thread from the mod's own asset PNGs. The SPRITE atlas packs the
 * vanilla {@code cherry_0..11} frames (copied into mod assets) for the ALPHA
 * path plus the combat frames — vanilla {@code critical_hit}, {@code
 * enchanted_hit}, {@code damage} and {@code generic_0..7} (poof order 7→0) as
 * {@code combat_*} — for the OPAQUE combat emitters ({@code CombatSpecs});
 * 23 native-resolution rectangles in 32x27 pixels. The atlas id is owned here;
 * rectangles and shader frame indices share {@link ParticleAtlasLayout}.
 */
public final class ParticleAtlas {

    private static final String[] SPRITE_FILES = {
            "cherry_0", "cherry_1", "cherry_2", "cherry_3", "cherry_4", "cherry_5",
            "cherry_6", "cherry_7", "cherry_8", "cherry_9", "cherry_10", "cherry_11",
            // combat frames: frameBase 12..22 (see CombatSpecs); poof keeps the
            // vanilla poof.json order generic_7 → generic_0
            "combat_crit", "combat_magic", "combat_heart",
            "combat_poof_0", "combat_poof_1", "combat_poof_2", "combat_poof_3",
            "combat_poof_4", "combat_poof_5", "combat_poof_6", "combat_poof_7"
    };

    /** Shared ALPHA-sprite + OPAQUE-combat atlas (see class doc). */
    public static final ParticleAtlas SPRITE = new ParticleAtlas(SPRITE_FILES, false);
    /**
     * The vanilla allay, six sword tiers, LOD1 body, cargo and baked feathers share
     * one 96x64 texture. Mips stop before the aligned 16px regions mix.
     */
    public static final ParticleAtlas ALLAY = new ParticleAtlas(new String[] {
            "allay_0",
            "sword_wooden", "sword_stone", "sword_golden", "sword_iron",
            "sword_diamond", "sword_netherite", "allay_lod1_body" },
            true);

    private final String name;
    private final String[] files;
    private final int frames;
    /** Whether to generate mipmaps and minify through them on this atlas. */
    private final boolean mipmap;
    private int textureId = -1;
    private int width,height;
    public int width(){return width;}
    public int height(){return height;}

    private ParticleAtlas(String[] files, boolean mipmap) {
        this.files = files.clone();
        this.name = files[0].split("_")[0];
        this.frames = files.length;
        this.mipmap = mipmap;
    }

    public int frames() {
        return frames;
    }

    /** Whether the atlas is loaded (texture id valid). */
    public boolean ready() {
        return textureId >= 0;
    }

    public int textureId() {
        return textureId;
    }

    /**
     * Decodes {@code frames} PNGs from the mod's assets and uploads them as a
     * compact native-resolution atlas. Lazy on the render thread; no-op if loaded.
     */
    public void ensureLoaded() {
        if (textureId >= 0)
            return;
        try {
            Minecraft mc = Minecraft.getInstance();
            var rm = mc.getResourceManager();
            if (rm == null)
                return;

            NativeImage[] imgs = new NativeImage[frames];
            for (int i = 0; i < frames; i++) {
                ResourceLocation id = CreateManaIndustry.modLoc("textures/particle/" + files[i] + ".png");
                try (InputStream in = rm.open(id)) {
                    imgs[i] = NativeImage.read(in);
                } catch (Exception e) {
                    CreateManaIndustry.LOGGER.warn(CMILog.PARTICLES + "cannot read sprite {}", id, e);
                    for (int j = 0; j <= i; j++)
                        if (imgs[j] != null)
                            imgs[j].close();
                    return;
                }
            }

            int texW = this==ALLAY?ParticleAtlasLayout.ALLAY_WIDTH:ParticleAtlasLayout.SPRITE_WIDTH;
            int texH = this==ALLAY?ParticleAtlasLayout.ALLAY_HEIGHT:ParticleAtlasLayout.SPRITE_HEIGHT;
            NativeImage canvas = new NativeImage(texW, texH, true);
            try {
                for (int i = 0; i < frames; i++) {
                    ParticleAtlasLayout.copy(canvas,imgs[i],this==ALLAY?ParticleAtlasLayout.model(i):ParticleAtlasLayout.sprite(i));
                }

                if (this == ALLAY) {
                    AllayFeatherAppearance.bake(canvas, rm);
                    bakeCargo(canvas, rm);
                }
                int[] rgba = canvas.getPixelsRGBA();
                int texelCount = rgba.length;
                ByteBuffer pixels = ByteBuffer.allocateDirect(texelCount * 4)
                        .order(ByteOrder.nativeOrder());
                for (int v : rgba)
                    pixels.putInt(v);
                pixels.flip();

                textureId = upload(texW, texH, pixels, mipmap ? ParticleAtlasLayout.ALLAY_MAX_MIP : 0);
                width=texW;height=texH;

                CreateManaIndustry.LOGGER.info(CMILog.PARTICLES + "sprite atlas {} ready: {}x{}",
                        name, texW, texH);
            } finally {
                // close on EVERY path — a failure mid-compose/mid-upload must
                // not leak the canvas or the frame images (the old code only
                // closed them on the success path)
                canvas.close();
                for (NativeImage img : imgs)
                    img.close();
            }
        } catch (RuntimeException | LinkageError e) {
            free();
            CreateManaIndustry.LOGGER.error(CMILog.PARTICLES + "failed to build sprite atlas {}", name, e);
        }
    }

    private static int upload(int width, int height, ByteBuffer pixels, int maxMip) {
        // A burner can first load this atlas inside the block-entity pass, while
        // vanilla/Iris still expect their cached texture on the active unit.
        GpuGlErrors.begin("Creating particle atlas");
        int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        try {
            GL45.glTextureStorage2D(texture, maxMip + 1, GL11.GL_RGBA8, width, height);
            GL45.glTextureParameteri(texture, GL12.GL_TEXTURE_MAX_LEVEL, maxMip);
            GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_MIN_FILTER,
                    maxMip > 0 ? GL11.GL_NEAREST_MIPMAP_LINEAR : GL11.GL_NEAREST);
            GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL45.glTextureParameteri(texture, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            try (var unpack = ParticleGLUtil.clientUploadScope()) {
                GL45.glTextureSubImage2D(texture, 0, 0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            }
            // Stop before aligned 16x16 sword/body regions can blend together.
            if (maxMip > 0) GL45.glGenerateTextureMipmap(texture);
            GpuGlErrors.check("Creating particle atlas");
            return texture;
        } catch (RuntimeException | LinkageError failure) {
            GL11.glDeleteTextures(texture);
            throw failure;
        }
    }

    private static void bakeCargo(NativeImage canvas, net.minecraft.server.packs.resources.ResourceManager rm) {
        String[] files = {"block/cobblestone", "block/gravel", "block/sand", "block/glass",
                "block/amethyst_block", "item/iron_nugget", "item/flint", "item/clay_ball"};
        for (int i = 0; i < files.length; i++) {
            var id = ResourceLocation.withDefaultNamespace("textures/" + files[i] + ".png");
            var rect = ParticleAtlasLayout.model(8 + i);
            try (InputStream in = rm.open(id); NativeImage image = NativeImage.read(in)) {
                // Sample the first square frame of animated or high resolution packs.
                int size = Math.min(image.getWidth(), image.getHeight());
                for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++)
                    canvas.setPixelRGBA(rect.x() + x, rect.y() + y,
                            image.getPixelRGBA(x * size / 16, y * size / 16));
            } catch (Exception ex) {
                CreateManaIndustry.LOGGER.warn(CMILog.PARTICLES + "cannot bake cargo {}", id, ex);
            }
        }
    }

    /** Binds the atlas on the given texture unit (shader samples it there). */
    public void bind(int unit) {
        if (textureId < 0)
            return;
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
    }

    public void free() {
        if (textureId >= 0) {
            com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteTexture(textureId);
            textureId = -1;
            width=height=0;
        }
    }
}
