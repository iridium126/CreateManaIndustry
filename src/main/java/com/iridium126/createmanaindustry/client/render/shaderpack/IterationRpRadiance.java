package com.iridium126.createmanaindustry.client.render.shaderpack;

/** Scene radiance in the IterationRP colortex6 domain, prior to exposure. */
final class IterationRpRadiance {
    static final float MIST_EMISSION_RATIO = 0.50f;

    private IterationRpRadiance() {}

    static float scale(WorldEffectPass pass) {
        if (pass.mist()) return 0.10f;
        if (pass.probe()) return 0.025f;
        return 0.035f;
    }
}
