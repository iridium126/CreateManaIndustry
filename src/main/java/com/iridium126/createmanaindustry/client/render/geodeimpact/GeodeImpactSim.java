package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45;

import java.nio.ByteBuffer;

/** Per-impact GPU fields, sized once per quality tier and screen. */
final class GeodeImpactSim implements AutoCloseable {
    final GeodeImpactPreset preset;
    final double originX, originY, originZ;
    final double blastX, blastY, blastZ;
    final AABB bounds;
    int gasA, gasB, gasTmp, velA, velB, prsA, prsB, curl, lightA, lightB, farA, farB, keyT, mask;
    int raw, out, history;
    int sparks;
    int marchW, marchH;
    boolean historyValid;

    GeodeImpactSim(GeodeImpactPreset preset, Vec3 impact, GeodeImpactMode mode) {
        this.preset = preset;
        bounds = boundsAt(impact, mode);
        originX = bounds.minX;
        originY = bounds.minY;
        originZ = bounds.minZ;
        blastX = impact.x;
        blastY = impact.y + 1.0;
        blastZ = impact.z;
        try {
            gasA = gas(preset);
            gasB = gas(preset);
            gasTmp = gas(preset);
            velA = vel(preset);
            velB = vel(preset);
            prsA = prs(preset);
            prsB = prs(preset);
            curl = curl(preset);
            lightA = light(preset.nearLight());
            lightB = light(preset.nearLight());
            farA = light(preset.farLight());
            farB = light(preset.farLight());
            keyT = light(preset.velocity());
            mask = GeodeImpactGpu.texture3D(preset.velocity(),
                    GL30.GL_R8UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE, false);
            if (mode == GeodeImpactMode.LAND) {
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

    static AABB boundsAt(Vec3 impact, GeodeImpactMode mode) {
        double size = GeodeImpactPreset.BOX_SIZE;
        double x = impact.x - size * .5;
        double y = impact.y - (mode == GeodeImpactMode.STEAM ? 0 : 2.0);
        double z = impact.z - size * .5;
        return new AABB(x, y, z, x + size, y + size, z + size);
    }

    private static int gas(GeodeImpactPreset p) {
        return light(p.gas());
    }

    private static int vel(GeodeImpactPreset p) {
        return light(p.velocity());
    }

    private static int prs(GeodeImpactPreset p) {
        return GeodeImpactGpu.texture3D(p.velocity(), GL30.GL_RGBA32F, GL11.GL_RGBA, GL11.GL_FLOAT, false);
    }

    private static int curl(GeodeImpactPreset p) {
        return GeodeImpactGpu.texture3D(p.velocity(), GL30.GL_RGBA16F, GL11.GL_RGBA, GL30.GL_HALF_FLOAT, false);
    }

    private static int light(int size) {
        return GeodeImpactGpu.texture3D(size, GL30.GL_RGBA16F, GL11.GL_RGBA, GL30.GL_HALF_FLOAT, true);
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
        for (int texture : new int[]{gasA, gasB, gasTmp, velA, velB, prsA, prsB, curl,
                lightA, lightB, farA, farB, keyT, mask}) {
            GpuObjectNames.deleteTexture(texture);
        }
        if (sparks != 0) GpuBufferNames.delete(sparks);
        sparks = 0;
    }
}
