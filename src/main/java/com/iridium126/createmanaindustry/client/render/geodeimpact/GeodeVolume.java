package com.iridium126.createmanaindustry.client.render.geodeimpact;

import net.minecraft.world.phys.Vec3;

/** A single independent fluid field and its camera history. */
abstract class GeodeVolume {
    final int seed;
    final GeodeImpactClock clock = new GeodeImpactClock();
    GeodeImpactSim sim;
    double simTime;
    boolean prepared;

    GeodeVolume(int seed) {
        this.seed = seed;
    }

    abstract Vec3 center();
    double stepSeconds() { return GeodeImpactClock.STEP; }
    abstract float visibility();
    abstract int sparkCount();
}
