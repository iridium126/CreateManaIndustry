package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.world.phys.Vec3;

/**
 * Server-side mirror of the growth birth ring in {@code chunks/storm_home.glsl}
 * ({@code cmiStormBirth}). Growth-sourced members spawn outside the visible
 * envelope and fly in at the GPU speed cap; the server needs the same start
 * point to keep its return-distance estimate honest.
 */
public final class StormBirthRules {
    /** Golden-angle step; must match {@code cmiStormBirth}. */
    private static final double ANGLE_STEP = 2.399963;
    /** Ring offset beyond the storm radius; must match {@code cmiStormBirth}. */
    private static final double RING_REACH = 120;
    /**
     * Extra blocks the server assumes a newborn still owes: the 1 Hz centre
     * packet that reveals the new index plus the client's spawn backlog.
     */
    public static final double MARGIN = 12;

    private StormBirthRules() {}

    public static Vec3 ring(int member, double radius, Vec3 center) {
        double angle = member * ANGLE_STEP;
        double reach = RING_REACH + radius;
        return center.add(Math.cos(angle) * reach, 0, Math.sin(angle) * reach);
    }

    /** Farthest possible ring reach, in blocks. */
    public static double maxReach() {
        return RING_REACH + AllayStormData.RADIUS_MAX;
    }
}
