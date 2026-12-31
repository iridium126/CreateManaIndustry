package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.Section;
import net.minecraft.world.phys.Vec3;
import java.util.List;

/** An impact keeps the same world bounds and collision lease as its grid gets coarser. */
final class GeodeImpactState extends GeodeVolume {
    final long id;
    final Vec3 point;
    final GeodeImpactLook look;
    final GeodeImpactMode mode;
    final GeodeImpactBody body;
    final List<Section> lease;
    final GeodeImpactPreset initial;
    double endTime, fadeStart;
    float fadeScale = 1f;
    double nextRaster;
    long rasterRevision = Long.MIN_VALUE;
    boolean dissipating;
    int stage;
    java.util.UUID bodyId;
    int trailCount;
    float[] trails;

    /** Matches the 64-byte Shard layout. Positions are relative to the contact in solver units. */
    void trail(Vec3 from, Vec3 to, float age, int mineral) {
        int cap = com.iridium126.createmanaindustry.content.allaystorm.GeodeImpactProfile.MAX_FRAGMENTS;
        if (trailCount >= cap) return;
        if (trails == null) trails = new float[cap * 16];
        int at = trailCount++ * 16;
        float s = look.scale();
        trails[at] = (float) ((to.x - point.x) / s);
        trails[at + 1] = (float) ((to.y - point.y) / s);
        trails[at + 2] = (float) ((to.z - point.z) / s);
        trails[at + 3] = Math.max(.105f, .46f / s);
        trails[at + 7] = age;
        trails[at + 8] = (float) ((from.x - point.x) / s);
        trails[at + 9] = (float) ((from.y - point.y) / s);
        trails[at + 10] = (float) ((from.z - point.z) / s);
        trails[at + 11] = mineral;
    }

    GeodeImpactState(long id, Vec3 point, GeodeImpactBody body, GeodeImpactLook look, int seed,
                     GeodeImpactMode mode, GeodeImpactSim sim, List<Section> lease) {
        super(seed);
        this.id = id;
        this.point = point;
        this.body = body;
        this.look = look;
        this.mode = mode;
        this.sim = sim;
        this.lease = lease;
        initial = sim == null ? null : sim.preset;
        endTime = look.duration();
        fadeStart = endTime * .69;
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

    int desiredStage() {
        if (dissipating || simTime >= 10) return 3;
        if (simTime >= 6) return 2;
        return simTime >= GeodeImpactLook.FRAGMENT_END ? 1 : 0;
    }

    @Override double stepSeconds() { return (stage + 1) * GeodeImpactClock.STEP; }
    @Override Vec3 center() { return point; }
    @Override int sparkCount() { return stage == 0 && simTime < GeodeImpactLook.SPARK_END ? look.sparkCount() : 0; }
    int fragmentCount() {
        if (stage != 0 || simTime >= GeodeImpactLook.FRAGMENT_END) return 0;
        return bodyId == null ? look.fragments() : Math.min(19, look.fragments());
    }

    @Override float visibility() {
        return fadeScale * GeodeImpactClock.fade(simTime, fadeStart, endTime);
    }

    float fireGain() { return GeodeImpactClock.fade(simTime, 3.25, 5.5); }

    float spillGain() {
        return mode == GeodeImpactMode.LAND ? 1.2f * look.strength() * visibility() * fireGain() : 0f;
    }
}
