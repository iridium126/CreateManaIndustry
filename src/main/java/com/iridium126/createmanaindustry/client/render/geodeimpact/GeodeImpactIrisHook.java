package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects;
import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectPass;
import foundry.veil.api.client.render.shader.program.UniformAccess;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL33;

/**
 * Registers the impact volume with the shared Iris compositor. The volume is
 * prepared in compute and the pass only resolves the prepared texture with the
 * pack's exposure, gamma and bloom downstream.
 */
public final class GeodeImpactIrisHook {
    private static boolean registered;
    private static final String PASS_ID = "geode_impact";

    private GeodeImpactIrisHook() {}

    public static void init() {
        if (registered) return;
        registered = true;
        IrisWorldEffects.register(new WorldEffectPass(PASS_ID, "geode_impact_iris",
                GeodeImpactRuntime.INSTANCE::irisEnabled,
                GeodeImpactRuntime.INSTANCE::irisPrepare,
                GeodeImpactIrisHook::uniforms, false, false, true));
    }

    static boolean drawn(long token) {
        return IrisWorldEffects.drawn(PASS_ID, token);
    }

    private static void uniforms(UniformAccess shader) {
        var runtime = GeodeImpactRuntime.INSTANCE;
        int volume = runtime.irisVolume();
        setInt(shader, "CmiVolumeReady", volume == 0 ? 0 : 1);
        setInt(shader, "CmiVolume", 4);
        setInt(shader, "CmiLightFar[0]", 5);
        setInt(shader, "CmiLightFar[1]", 6);
        if (volume == 0) return;
        GpuBindings.texture(4, GL11.GL_TEXTURE_2D, volume);
        GL33.glBindSampler(4, 0);
        double size = GeodeImpactPreset.BOX_SIZE;
        setVector(shader, "CmiBox", size, size, size);
        lightPlacement(shader, 0, runtime.lightFrame(0));
        lightPlacement(shader, 1, runtime.lightFrame(1));
    }

    private static void lightPlacement(UniformAccess shader, int index, GeodeImpactRuntime.LightFrame light) {
        var origin = shader.getUniform(index == 0 ? "CmiOriginGain[0]" : "CmiOriginGain[1]");
        if (origin == null) return;
        if (light == null) {
            origin.setVector(0, 0, 0, 0);
            return;
        }
        int unit = 5 + index;
        GpuBindings.texture(unit, GL12.GL_TEXTURE_3D, light.texture());
        GL33.glBindSampler(unit, 0);
        origin.setVector((float) light.originX(), (float) light.originY(), (float) light.originZ(), light.gain());
        setVector(shader, index == 0 ? "CmiBlast[0]" : "CmiBlast[1]", light.blastX(), light.blastY(), light.blastZ());
    }

    private static void setInt(UniformAccess shader, String name, int value) {
        var uniform = shader.getUniform(name);
        if (uniform != null) uniform.setInt(value);
    }

    private static void setVector(UniformAccess shader, String name, double x, double y, double z) {
        var uniform = shader.getUniform(name);
        if (uniform != null) uniform.setVector((float) x, (float) y, (float) z);
    }
}
