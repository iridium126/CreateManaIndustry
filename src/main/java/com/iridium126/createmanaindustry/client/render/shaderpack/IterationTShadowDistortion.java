package com.iridium126.createmanaindustry.client.render.shaderpack;

import net.irisshaders.iris.shadows.ShadowRenderer;

/**
 * iterationT shadow distortion — the classic linear length compression with a
 * constant bias, plus an extra margin factor:
 * <pre>
 * // Lib/Programs/Gbuffers/Shadow_VS.glsl (Sunlight_Shadow.glsl mirrors it):
 * float dist = length(clip.xy);
 * float distortFactor = (1.0 - SHADOW_MAP_BIAS) + dist * SHADOW_MAP_BIAS;
 * gl_Position.xy *= 0.95 / distortFactor;
 * </pre>
 * Detection requires both the exact distortion expression and the exact margin
 * application; any drift across pack versions fails open.
 */
final class IterationTShadowDistortion extends StructuralShadowDistortion {

    /** The exact linear-in-length distortion expression shared by both stages. */
    private static final SourcePattern SIGNATURE = SourcePattern.of(
            "\\(1\\.0\\s*-\\s*SHADOW_MAP_BIAS\\)\\s*\\+\\s*dist\\s*\\*\\s*SHADOW_MAP_BIAS");
    /** Margin baked into the pack's shadow vertex stage. */
    private static final SourcePattern MARGIN = SourcePattern.of(
            "gl_Position\\.xy\\s*\\*=\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*/\\s*distortFactor", "margin");
    /** The bias slider define in Lib/Settings.glsl. */
    private static final SourcePattern BIAS_DEFINE = SourcePattern.of(
            "#define\\s+SHADOW_MAP_BIAS\\s*([-+]?[0-9]*\\.?[0-9]+)", "bias");
    private static final StructureRule RULE = StructureRule.all(
            StructureRule.anyText(SIGNATURE),
            StructureRule.anyText(MARGIN),
            StructureRule.anyText(BIAS_DEFINE),
            StructureRule.where((view, bindings) -> {
                Float margin = number(bindings.text("margin"));
                return margin != null && margin > 0 && number(bindings.text("bias")) != null;
            }));

    /**
     * Iris' default ortho z scale for the projection-null fallback: m22 of an
     * ortho over the default near 0.05 / far 256 planes.
     */
    private static final float DEFAULT_ORTHO_M22 = -2.0F / (256.0F - 0.05F);

    IterationTShadowDistortion() {
        super(RULE);
    }

    @Override
    public int glslMode() {
        return 5;
    }

    @Override
    public String displayName() {
        return "linear-margin (iterationT SHADOW_MAP_BIAS)";
    }

    @Override
    public ShaderPackFamily family() {
        return ShaderPackFamily.ITERATION;
    }

    @Override
    protected PackShadowParams parameters(SourceView view, Bindings bindings) {
        Float margin = number(bindings.text("margin"));
        Float shippedBias = number(bindings.text("bias"));
        if (margin == null || margin <= 0 || shippedBias == null)
            throw new IllegalStateException("iterationT shadow distortion contract changed");
        // The bias is a user-facing slider; the persisted option file carries
        // non-default overrides just like the Bliss DH-shadowmap gate.
        float bias = (float) ActivePackOptions.doubleValue(PackOptionBindings.SHADOW_MAP_BIAS.key(), shippedBias);
        return new PackShadowParams(glslMode(), bias, depthScale(), 0.0F, 0.0F, 0.0F, margin);
    }

    /**
     * Ratio between the mist shader's clip z and the pack's rebuilt clip z:
     * (-m00 * 0.5) / m22 of the live shadow projection. Falls back to Iris'
     * default-ortho m22 combined with the current half-plane while the shadow
     * renderer has not produced a projection yet.
     */
    private static float depthScale() {
        try {
            if (ShadowRenderer.PROJECTION != null) {
                float m00 = ShadowRenderer.PROJECTION.m00();
                float m22 = ShadowRenderer.PROJECTION.m22();
                if (m00 > 0.0F && m22 < 0.0F)
                    return (-m00 * 0.5F) / m22;
            }
        } catch (RuntimeException | LinkageError e) {
            // fall through to the default-ortho estimate
        }
        int halfPlane = EuclideanShadowDistortion.shadowDistance();
        return (0.5F / Math.max(halfPlane, 1)) / -DEFAULT_ORTHO_M22;
    }

    private static Float number(String value) {
        if (value == null) return null;
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException failure) {
            return null;
        }
    }
}
