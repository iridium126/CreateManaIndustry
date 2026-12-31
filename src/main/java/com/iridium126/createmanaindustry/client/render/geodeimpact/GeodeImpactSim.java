package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45;

import java.nio.ByteBuffer;
import java.util.Map;

/** Per-volume GPU fields, sized once per quality tier and screen. */
final class GeodeImpactSim implements AutoCloseable {
    GeodeImpactPreset preset;
    final boolean flight;
    final double originX, originY, originZ;
    final double blastX, blastY, blastZ;
    final AABB bounds;
    int gasA, gasB, velA, velB, prsA, prsB, curl, lightA, lightB, farA, farB, keyT, mask;
    int rock, tiles, fragments;
    private Scratch scratch;
    int surfaceDistance, samplesPerBlock;
    StormGeodeVoxels uploadedPlot;
    Vec3 uploadedPitch;
    int raw, out, history;
    int sparks;
    int marchW, marchH;
    boolean historyValid;

    /** Launch fields occupy the reference 2:1:1 domain in the moving body frame. */
    GeodeImpactSim(GeodeImpactPreset preset) {
        this(preset, new AABB(-4, -6, -6, 20, 6, 6), Vec3.ZERO, true, true);
    }

    GeodeImpactSim(GeodeImpactPreset preset, Vec3 impact, GeodeImpactMode mode, GeodeImpactLook look) {
        this(preset, boundsAt(impact, mode, look), impact, false, mode == GeodeImpactMode.LAND);
    }

    GeodeImpactSim coarser(GeodeImpactPreset next) {
        return new GeodeImpactSim(next, bounds, new Vec3(blastX, blastY, blastZ), false, false);
    }

    private GeodeImpactSim(GeodeImpactPreset preset, AABB bounds, Vec3 source, boolean flight, boolean particles) {
        this.preset = preset;
        this.flight = flight;
        this.bounds = bounds;
        originX = bounds.minX;
        originY = bounds.minY;
        originZ = bounds.minZ;
        blastX = source.x;
        blastY = source.y;
        blastZ = source.z;
        try {
            gasA = field(preset.gas());
            gasB = field(preset.gas());
            velA = field(preset.velocity());
            velB = field(preset.velocity());
            prsA = pressure(preset.velocity());
            prsB = pressure(preset.velocity());
            curl = field(preset.velocity());
            lightA = field(preset.nearLight());
            lightB = field(preset.nearLight());
            farA = field(preset.farLight());
            farB = field(preset.farLight());
            keyT = GeodeImpactGpu.texture3D(preset.velocity(), crossSection(preset.velocity()),
                    GL30.GL_R16F, GL11.GL_RED, GL30.GL_HALF_FLOAT, true);
            if (!flight) {
                mask = GeodeImpactGpu.texture3D(preset.velocity(), preset.velocity(),
                        GL30.GL_R8UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, false);
                tiles = GeodeImpactGpu.texture3D(preset.farLight(), preset.farLight(),
                        GL30.GL_R32UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, false);
                fragments = GL45.glCreateBuffers();
                GL45.glNamedBufferData(fragments, GeodeImpactLook.MAX_FRAGMENTS * 64L, GL15.GL_DYNAMIC_COPY);
                GL45.glClearNamedBufferData(fragments, GL30.GL_R32UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT,
                        (ByteBuffer) null);
            }
            if (particles) {
                sparks = GL45.glCreateBuffers();
                GL45.glNamedBufferData(sparks, (long) GeodeImpactPreset.MAX_SPARKS * 32L, GL15.GL_DYNAMIC_COPY);
                GL45.glClearNamedBufferData(sparks, GL30.GL_R32UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT,
                        (ByteBuffer) null);
            }
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    static AABB boundsAt(Vec3 impact, GeodeImpactMode mode, GeodeImpactLook look) {
        double size = look.side();
        double x = impact.x - size * .5;
        double y = impact.y - (mode == GeodeImpactMode.STEAM ? 0 : size / 6);
        double z = impact.z - size * .5;
        return new AABB(x, y, z, x + size, y + size, z + size);
    }

    int crossSection(int size) { return flight ? size / 2 : size; }

    /** MacCormack passes are serialized. One scratch volume per live grid shape is enough. */
    static final class Scratch {
        final int texture;
        int users;
        Scratch(int texture) { this.texture = texture; }
    }
    private Map<Integer, Scratch> pool;
    private int scratchKey() { return flight ? -preset.gas() : preset.gas(); }
    int scratch(Map<Integer, Scratch> owner) {
        if (scratch == null) {
            pool = owner;
            scratch = pool.computeIfAbsent(scratchKey(), ignored -> new Scratch(field(preset.gas())));
            scratch.users++;
        }
        return scratch.texture;
    }

    private int pressure(int size) {
        return GeodeImpactGpu.texture3D(size, crossSection(size), GL30.GL_RGBA32F, GL11.GL_RGBA, GL11.GL_FLOAT, false);
    }

    private int field(int size) {
        return GeodeImpactGpu.texture3D(size, crossSection(size), GL30.GL_RGBA16F, GL11.GL_RGBA, GL30.GL_HALF_FLOAT, true);
    }

    void resize(int screenWidth, int screenHeight) {
        int w = preset.marchSize(screenWidth), h = preset.marchSize(screenHeight);
        if (raw != 0 && (w != marchW || h != marchH)) {
            deleteTargets();
        }
        if (raw == 0) {
            raw = GeodeImpactGpu.texture2D(w, h, false);
            out = GeodeImpactGpu.texture2D(w, h, true);
            history = GeodeImpactGpu.texture2D(w, h, true);
            marchW = w;
            marchH = h;
            historyValid = false;
        }
    }

    int resetHistory(boolean cameraCut) {
        return !historyValid || cameraCut ? 1 : 0;
    }

    private void deleteTargets() {
        GpuObjectNames.deleteTexture(raw);
        GpuObjectNames.deleteTexture(out);
        GpuObjectNames.deleteTexture(history);
        raw = out = history = 0;
    }

    @Override
    public void close() {
        deleteTargets();
        if (scratch != null && --scratch.users == 0) {
            pool.remove(scratchKey());
            GpuObjectNames.deleteTexture(scratch.texture);
        }
        scratch = null;
        for (int texture : new int[]{gasA, gasB, velA, velB, prsA, prsB, curl,
                lightA, lightB, farA, farB, keyT, mask, surfaceDistance, rock, tiles}) {
            GpuObjectNames.deleteTexture(texture);
        }
        if (sparks != 0) GpuBufferNames.delete(sparks);
        if (fragments != 0) GpuBufferNames.delete(fragments);
        fragments = 0;
        sparks = 0;
    }
}
