package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactMode;
import com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime;
import com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets;
import com.iridium126.createmanaindustry.content.allaystorm.GeodeImpactProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.phys.Vec3;

/** Client-side handoff from Sable flight to the geode impact. */
public final class StormGeodeEffects {
    private StormGeodeEffects() {}

    static void accept(StormFormationPackets.Frame frame) {
        var runtime = GeodeImpactRuntime.INSTANCE;
        if (frame.phase() != StormFormationPackets.LAUNCH) {
            // Always terminate the tracked body, including out-of-range impacts and cancelled shots.
            runtime.stopLaunch(frame.body(), frame.id());
            if (frame.phase() == StormFormationPackets.END) return;
        }
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.player.distanceToSqr(frame.center()) > 224 * 224) return;
        if (frame.phase() == StormFormationPackets.LAUNCH) {
            if (frame.body() != null) runtime.launch(frame.body(), frame.center(), frame.radius(), frame.id());
            StormAudio.play(StormAudio.Cue.BLOOM, frame.center().x, frame.center().y, frame.center().z, 1);
            return;
        }
        var profile = new GeodeImpactProfile(frame.radius(), frame.power(), frame.craterRadius(), frame.wet());
        playImpact(frame.center(), frame.power(), frame.wet());
        var surface = frame.wet() ? waterAt(mc.level, frame.center()) : null;
        Vec3 point = surface == null ? frame.center() : new Vec3(frame.center().x,
                surface.getY() + mc.level.getFluidState(surface).getHeight(mc.level, surface), frame.center().z);
        runtime.spawn(point, profile, frame.id(), frame.body());
    }

    public static boolean previewLaunch(float radius, int seed) {
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return false;
        var camera = mc.gameRenderer.getMainCamera();
        var left = camera.getLeftVector();
        var look = camera.getLookVector();
        return GeodeImpactRuntime.INSTANCE.previewLaunch(camera.getPosition(), new Vec3(look.x, look.y, look.z),
                new Vec3(-left.x, -left.y, -left.z), radius, seed);
    }

    /** Local preview. Only real hits receive authoritative size and water flags. */
    public static boolean impact(Vec3 point, float power, int seed, float radius, java.util.UUID body) {
        var level = Minecraft.getInstance().level;
        if (level == null) return false;
        BlockPos water = waterAt(level, point);
        playImpact(point, power, water != null);
        Vec3 effectPoint = water == null ? point
                : new Vec3(point.x, water.getY() + level.getFluidState(water).getHeight(level, water), point.z);
        return GeodeImpactRuntime.INSTANCE.spawn(effectPoint,
                GeodeImpactProfile.of(radius, power, water != null, GeodeImpactProfile.DEFAULT_LIMIT), seed, body);
    }

    public static void playImpact(Vec3 point, float power, boolean wet) {
        float strength = (net.minecraft.util.Mth.clamp(power, 10f, 20f) - 10f) * .8f;
        float gain = (.85f + strength * .05f) * (wet ? .72f : 1);
        StormAudio.play(StormAudio.Cue.TIDE, point.x, point.y, point.z, gain);
    }

    public static boolean strike(Vec3 point, float power, float radius, int seed) {
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return false;
        var left = mc.gameRenderer.getMainCamera().getLeftVector();
        BlockPos water = waterAt(mc.level, point);
        if (water != null) point = new Vec3(point.x, water.getY() + mc.level.getFluidState(water).getHeight(mc.level, water), point.z);
        return GeodeImpactRuntime.INSTANCE.previewStrike(point, new Vec3(-left.x, 0, -left.z).normalize(),
                radius, power, seed, GeodeImpactMode.of(water != null));
    }

    private static BlockPos waterAt(ClientLevel level, Vec3 point) {
        var p = BlockPos.containing(point);
        BlockPos surface = null;
        for (int y = -1; y <= 3; y++) {
            var pos = p.above(y);
            var fluid = level.getFluidState(pos);
            if (fluid.is(FluidTags.WATER)) {
                if (y >= 0 || pos.getY() + fluid.getHeight(level, pos) >= point.y - .05) surface = pos;
            } else if (surface != null) {
                break;
            }
        }
        return surface;
    }
}
