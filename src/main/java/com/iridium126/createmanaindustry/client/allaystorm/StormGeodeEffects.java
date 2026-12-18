package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactMode;
import com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Vector3f;

/** Client-side trail particles for the geode launch and the impact event handoff. */
public final class StormGeodeEffects {
    private static final int MAX_TRAILS = 64;
    private static final DustParticleOptions GOLD = new DustParticleOptions(new Vector3f(1, .66f, .2f), .78f);
    private static final DustParticleOptions BLUE = new DustParticleOptions(new Vector3f(.18f, .73f, 1), 1.05f);
    private static final ArrayDeque<Trail> trails = new ArrayDeque<>();
    private static ClientLevel level;
    private static int lastTrailTick;

    private static final class Trail {
        final UUID body;
        Vec3 previous;
        final long start;
        Trail(UUID body, Vec3 point, long start) {
            this.body = body;
            this.previous = point;
            this.start = start;
        }
    }

    private StormGeodeEffects() {}

    static void accept(StormGeodePackets.Frame frame) {
        syncWorld();
        if (level == null || Minecraft.getInstance().player == null
                || Minecraft.getInstance().player.distanceToSqr(frame.center()) > 224 * 224) return;
        long tick = level.getGameTime();
        if (frame.phase() == StormGeodePackets.LAUNCH) {
            if (frame.body() != null) limit(trails, new Trail(frame.body(), frame.center(), tick));
            level.playLocalSound(frame.center().x, frame.center().y, frame.center().z, SoundEvents.AMETHYST_BLOCK_CHIME,
                    SoundSource.HOSTILE, 3f, .65f, true);
            return;
        }
        impact(frame.center(), frame.power(), frame.id());
    }

    /**
     * The single impact-burst entry point. A real IMPACT frame and
     * {@code /cmi particle emit storm_geode_impact} call this, so a preview is the real effect.
     */
    public static boolean impact(Vec3 point, float power, int seed) {
        syncWorld();
        if (level == null) return false;
        BlockPos water = waterAt(point);
        float strength = (net.minecraft.util.Mth.clamp(power, 10f, 20f) - 10f) * .8f;
        float volume = 3.5f + strength * .12f;
        float pitch = .52f + strength * .012f;
        level.playLocalSound(point.x, point.y, point.z, SoundEvents.AMETHYST_CLUSTER_BREAK, SoundSource.BLOCKS, volume, pitch, true);
        Vec3 effectPoint = water == null ? point
                : new Vec3(point.x, water.getY() + level.getFluidState(water).getHeight(level, water), point.z);
        GeodeImpactRuntime.INSTANCE.spawn(effectPoint, power, seed, GeodeImpactMode.of(water != null));
        return true;
    }

    private static BlockPos waterAt(Vec3 point) {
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

    private static <T> void limit(ArrayDeque<T> list, T value) {
        if (list.size() == MAX_TRAILS) list.removeFirst();
        list.addLast(value);
    }

    private static void syncWorld() {
        var current = Minecraft.getInstance().level;
        if (level != current) {
            level = current;
            trails.clear();
            lastTrailTick = Integer.MIN_VALUE;
        }
    }

    public static void render(RenderLevelStageEvent event) {
        syncWorld();
        if (level == null || trails.isEmpty()) return;
        long tick = level.getGameTime();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        trails(tick, partial);
    }

    private static void trails(long tick, float partial) {
        if (lastTrailTick == (int) tick) return;
        lastTrailTick = (int) tick;
        for (Iterator<Trail> iterator = trails.iterator(); iterator.hasNext();) {
            var trail = iterator.next();
            if (tick - trail.start > 38) {
                iterator.remove();
                continue;
            }
            Vec3 at = StormGeodeClient.bodyCenter(trail.body, partial);
            if (at == null) continue;
            Vec3 travel = at.subtract(trail.previous);
            if (travel.lengthSqr() > 256) {
                trail.previous = at;
                continue;
            }
            for (int i = 0; i < 16; i++) {
                double angle = i * 2.39996323 + tick * .41;
                Vec3 p = trail.previous.lerp(at, i / 16d).add(Math.cos(angle) * 1.25, Math.sin(angle) * 1.25, 0);
                level.addParticle(i % 3 == 0 ? GOLD : BLUE, p.x, p.y, p.z, -.1 * travel.x, 0, -.1 * travel.z);
            }
            trail.previous = at;
        }
    }
}
