package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.infrastructure.config.GeodeImpactQuality;

/** Cubic grids at the reference's voxel density for the 24-block world box. */
record GeodeImpactPreset(int gas, int jacobi, int steps, int marchQuarters) {
    static final double BOX_SIZE = 24.0;
    static final int MAX_SPARKS = 1_000;

    private static final GeodeImpactPreset LOW = new GeodeImpactPreset(128, 16, 48, 2);
    private static final GeodeImpactPreset MED = new GeodeImpactPreset(192, 24, 64, 2);
    private static final GeodeImpactPreset HIGH = new GeodeImpactPreset(256, 32, 96, 3);
    private static final GeodeImpactPreset ULTRA = new GeodeImpactPreset(320, 40, 128, 4);

    static GeodeImpactPreset of(GeodeImpactQuality quality) {
        return switch (quality) {
            case LOW -> LOW;
            case MED -> MED;
            case HIGH -> HIGH;
            case ULTRA -> ULTRA;
        };
    }

    int velocity() { return gas / 2; }
    int nearLight() { return gas / 4; }
    int farLight() { return gas / 8; }

    int marchSize(int pixels) {
        // ceil((pixels * scale) / 8) * 8, with one workgroup as the minimum.
        return Math.max(1, (pixels * marchQuarters + 31) / 32) * 8;
    }
}
