package com.iridium126.createmanaindustry.client.render.geodeimpact;

/** Physical dimensions are in blocks. Solve in a 24-unit cube to preserve optical depth and CFL. */
record GeodeImpactLook(float fireRadius, float flameHeight, float smokeHeight, float dustRadius,
                       float strength, int sparkCount, int fragments, float scale, float duration) {
    static final float FLASH_END = .14f;
    static final float PEAK = 1.05f;
    static final float SPARK_EMIT_END = 1.05f;
    static final double SPARK_END = 2.55;
    static final double FRAGMENT_END = 3.6;
    static final int MAX_FRAGMENTS = 20;

    static GeodeImpactLook of(float power, float radius, GeodeImpactMode mode) {
        float t = Math.clamp((power - 10f) / 10f, 0f, 1f);
        float fire = radius * (2.12f + .27f * t) + .85f * t;
        float dust = Math.max(fire * 1.82f, Math.min(power * 1.8f, radius * 5.1f));
        float side = Math.max(24, dust * 2.42f);
        float duration = Math.clamp(10f + .66f * radius + t * 2.7f, 12, 20);
        float strength = .94f + .28f * t;
        if (mode == GeodeImpactMode.STEAM)
            return new GeodeImpactLook(fire * .9f, 0, side * .54f, dust, strength, 0, 0, side / 24, duration * .8f);
        return new GeodeImpactLook(fire, fire * 1.72f, side * .69f, dust, strength,
                Math.round(112 + 110 * t), Math.round(10 + 10 * t), side / 24, duration);
    }

    double side() { return scale * GeodeImpactPreset.BOX_SIZE; }
}
