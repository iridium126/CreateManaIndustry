package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.content.allaystorm.GeodeImpactProfile;

/** Physical dimensions are in blocks. Solve in a 24-unit cube to preserve optical depth and CFL. */
record GeodeImpactLook(float fireRadius, float flameHeight, float smokeHeight, float dustRadius,
                       float strength, int sparkCount, int fragments, float scale, float duration, float crater) {
    static final float FLASH_END = .14f;
    static final float PEAK = 1.05f;
    static final float SPARK_EMIT_END = 1.05f;
    static final double SPARK_END = 2.55;
    static final double FRAGMENT_END = 3.6;
    static final int MAX_FRAGMENTS = 20;
    /** Maximum downward coverage relative to the destruction radius. */
    private static final double GROUND_DEPTH = 1.05;
    private static final float SMOKE = .69f;
    /** Matches sim_sources.comp: the gas cap ends 1 solver unit above uShape.z, and the top edge fades .059. */
    private static final float TOP_HEADROOM = 1 - .059f - 1 / 24f;

    static GeodeImpactLook of(float power, float radius, GeodeImpactMode mode) {
        return of(GeodeImpactProfile.of(radius, power, mode == GeodeImpactMode.STEAM, GeodeImpactProfile.DEFAULT_LIMIT));
    }

    static GeodeImpactLook of(GeodeImpactProfile profile) {
        float radius = profile.radius(), power = profile.power();
        float t = Math.clamp((power - 10f) / 10f, 0f, 1f);
        float fire = profile.fireRadius();
        float dust = profile.dustRadius();
        float side = Math.max(24, dust * 2.42f);
        float duration = Math.clamp(10f + .66f * radius + t * 2.7f, 12, 20);
        float strength = .94f + .28f * t;
        if (profile.wet())
            return new GeodeImpactLook(fire, 0, side * .54f, dust, strength, 0, 0, side / 24, duration * .8f, profile.crater());
        return new GeodeImpactLook(fire, fire * 1.72f, side * SMOKE, dust, strength,
                Math.round(112 + 110 * t), Math.round(10 + 10 * t), side / 24, duration, profile.crater());
    }

    private static double belowGround(double side, float crater) {
        // Keep the full smoke cap and top edge fade inside the fixed cube; cover only as much
        // of the crater depth as the remaining headroom allows.
        double cover = Math.min(GROUND_DEPTH * crater, side * (TOP_HEADROOM - SMOKE));
        return Math.max(side / 6, cover);
    }

    double belowGround() { return belowGround(side(), crater); }
    double side() { return scale * GeodeImpactPreset.BOX_SIZE; }
}
