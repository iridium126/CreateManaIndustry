package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.world.phys.Vec3;

/** World-space lengths shared by the dedicated server, previews and the volume solver. */
public record GeodeImpactProfile(float radius, float power, float crater, boolean wet) {
    public static final int DEFAULT_LIMIT = 48;
    public static final int MAX_FRAGMENTS = 12;
    public static final float STANDARD_RADIUS = 4.5f;

    public static GeodeImpactProfile of(float radius, float power, boolean wet, int limit) {
        radius = Math.clamp(radius, .5f, 48f);
        return new GeodeImpactProfile(radius, power, Math.min(limit, dust(radius, power)), wet);
    }

    private static float fire(float radius, float power) {
        float t = Math.clamp((power - 10f) * .1f, 0, 1);
        return radius * (2.12f + .27f * t) + .85f * t;
    }

    private static float dust(float radius, float power) {
        return Math.max(fire(radius, power) * 1.82f, Math.min(power * 1.8f, radius * 5.1f));
    }

    public float fireRadius() { return fire(radius, power) * (wet ? .9f : 1); }
    public float dustRadius() { return dust(radius, power); }

    public int fragmentCount() {
        int dry = Math.clamp(Math.round(radius + (power - 11) * .12f), 3, MAX_FRAGMENTS);
        return wet ? Math.max(1, Math.round(dry * .3f)) : dry;
    }

    /** Trim isolated protrusions, preserving the full span of a hollow shell. */
    public static float visualRadius(int[] xs, int[] ys, int[] zs, int count, Vec3 scale) {
        if (count < 1) return 0;
        int tail = count / 400;
        double a = span(xs, tail) * scale.x, b = span(ys, tail) * scale.y, c = span(zs, tail) * scale.z;
        return (float) ((a + b + c + Math.max(a, Math.max(b, c))) * .125);
    }

    private static int span(int[] counts, int tail) {
        int low = 0, high = counts.length - 1, skip = tail;
        while (counts[low] <= skip) skip -= counts[low++];
        while (counts[high] <= tail) tail -= counts[high--];
        return high - low + 1;
    }
}
