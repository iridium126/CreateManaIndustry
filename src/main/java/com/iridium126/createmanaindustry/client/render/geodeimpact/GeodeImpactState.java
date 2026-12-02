package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.Section;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** One live impact: fixed-step clock, prepared GPU fields and the collision-data lease. */
final class GeodeImpactState {
    final long id;
    final Vec3 point;
    final GeodeImpactLook look;
    final int seed;
    final GeodeImpactMode mode;
    final GeodeImpactSim sim;
    final List<Section> lease;
    final GeodeImpactClock clock = new GeodeImpactClock();
    double simTime;
    double endTime = GeodeImpactLook.SMOKE_FADE_END;
    double fadeStart = GeodeImpactLook.SMOKE_FADE_START;
    float fadeScale = 1f;
    double nextRaster = 0.5;
    boolean dissipating;
    boolean rasterized;
    boolean prepared;

    GeodeImpactState(long id, Vec3 point, float power, int seed, GeodeImpactMode mode,
                     GeodeImpactSim sim, List<Section> lease) {
        this.id = id;
        this.point = point;
        this.look = GeodeImpactLook.of(power, mode);
        this.seed = seed;
        this.mode = mode;
        this.sim = sim;
        this.lease = lease;
    }

    void dissipate(double duration) {
        if (dissipating) return;
        dissipating = true;
        if (simTime + duration < endTime) {
            fadeScale = visibility();
            fadeStart = simTime;
            endTime = simTime + duration;
        }
    }

    float visibility() {
        return fadeScale * GeodeImpactClock.fade(simTime, fadeStart, endTime);
    }

    float fireGain() {
        return GeodeImpactClock.fade(simTime, GeodeImpactLook.FIRE_FADE_START, GeodeImpactLook.FIRE_FADE_END);
    }

    float spillGain() {
        return mode == GeodeImpactMode.LAND ? 1.2f * look.strength() * visibility() * fireGain() : 0f;
    }
}
