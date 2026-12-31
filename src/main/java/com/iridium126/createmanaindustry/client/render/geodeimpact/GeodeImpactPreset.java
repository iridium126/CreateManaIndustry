package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.infrastructure.config.GeodeImpactQuality;

/** Long-axis size at the reference voxel density. The other axes are halved for flight. */
record GeodeImpactPreset(int gas, int jacobi, int steps, int marchQuarters) {
    static final double BOX_SIZE = 24.0;
    static final int MAX_SPARKS = 960;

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

    GeodeImpactPreset atStage(int stage) {
        return switch (stage) {
            case 0 -> this;
            case 1 -> new GeodeImpactPreset((gas * 2 / 3 + 15) & ~15, 14, Math.max(48, steps * 3 / 4), 2);
            case 2 -> new GeodeImpactPreset(gas / 2, 10, Math.max(40, steps / 2), 2);
            case 3 -> new GeodeImpactPreset(Math.clamp(gas / 2, 64, 96), 8, 40, 2);
            default -> throw new IllegalArgumentException("Unknown impact stage");
        };
    }

    int marchSize(int pixels) {
        // ceil((pixels * scale) / 8) * 8, with one workgroup as the minimum.
        return Math.max(1, (pixels * marchQuarters + 31) / 32) * 8;
    }
}
