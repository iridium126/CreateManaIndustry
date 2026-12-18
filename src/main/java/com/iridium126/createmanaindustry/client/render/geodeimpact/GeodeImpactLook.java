package com.iridium126.createmanaindustry.client.render.geodeimpact;

/** World-space targets and shared timing for the authored blast. Terrain can redirect the flow. */
record GeodeImpactLook(float fireRadius, float flameHeight, float smokeHeight, float dustRadius,
                       float strength, int sparkCount) {
    static final float FLASH_END = .15f;
    static final float PEAK = .6f;
    static final double FIRE_FADE_START = 2.0;
    static final double FIRE_FADE_END = 3.0;
    static final double SMOKE_FADE_START = 7.0;
    static final double SMOKE_FADE_END = 10.0;
    static final float SPARK_EMIT_END = .9f;
    static final double SPARK_END = 2.4;

    static GeodeImpactLook of(float power, GeodeImpactMode mode) {
        float t = Math.clamp((power - 10f) / 10f, 0f, 1f);
        float radius = curve(t, 3.5f, 5f, 8.5f);
        float flame = curve(t, 6f, 9f, 16f);
        float smoke = curve(t, 9f, 13f, 20f);
        float dust = curve(t, 5f, 7.5f, 11f);
        float strength = curve(t, .88f, 1f, 1.18f);
        if (mode == GeodeImpactMode.STEAM) {
            return new GeodeImpactLook(radius * .9f, 0f, smoke * .75f, dust, strength, 0);
        }
        int sparks = Math.round(curve(t, 500, 720, GeodeImpactPreset.MAX_SPARKS));
        return new GeodeImpactLook(radius, flame, smoke, dust, strength, sparks);
    }

    /** A quadratic through the authored endpoints and midpoint. */
    private static float curve(float t, float low, float mid, float high) {
        float bend = 2f * (high + low - 2f * mid);
        return low + t * (high - low - bend + t * bend);
    }
}
