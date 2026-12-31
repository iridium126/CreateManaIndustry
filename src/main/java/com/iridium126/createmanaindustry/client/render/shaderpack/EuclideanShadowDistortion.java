package com.iridium126.createmanaindustry.client.render.shaderpack;

import net.irisshaders.iris.gui.option.IrisVideoSettings;
import net.irisshaders.iris.shadows.ShadowRenderer;

/**
 * Complementary-style euclidean shadow distortion:
 * {@code distortFactor = length(clip.xy) * shadowMapBias + (1 - shadowMapBias)},
 * with {@code shadowMapBias = 1 - 25.6/shadowDistance}. Detected by the
 * {@code shadowMapBias} define in the pack's shaders; depth scale is a
 * hardcoded {@code 0.2}.
 */
final class EuclideanShadowDistortion extends StructuralShadowDistortion {

    private static final SourcePattern BIAS = SourcePattern.of(
            "(?m)^\\s*(?:#define\\s+|(?:const\\s+)?float\\s+)shadowMapBias\\s*[:=]?\\s*([^;\\r\\n]+)", "expr");
    private static final SourcePattern BIAS_EXPR = SourcePattern.of(
            "([-+]?[0-9]*\\.?[0-9]+)\\s*[-+]\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*/\\s*shadowDistance", "a", "b");
    private static final SourcePattern DEPTH_SCALE = SourcePattern.of(
            "gl_Position\\.z\\s*=\\s*gl_Position\\.z\\s*\\*\\s*([-+]?[0-9]*\\.?[0-9]+)", "depth");
    private static final StructureRule RULE = StructureRule.all(
            StructureRule.anyText(BIAS),
            StructureRule.where((view, bindings) -> biasShapeValid(bindings.text("expr"))));

    EuclideanShadowDistortion() {
        super(RULE);
    }

    @Override
    public int glslMode() {
        return 2;
    }

    @Override
    public String displayName() {
        return "euclidean (Complementary shadowMapBias)";
    }

    @Override
    protected PackShadowParams parameters(SourceView view, Bindings bindings) {
        Float bias = evaluateBias(bindings.text("expr"));
        Float depth = number(view.findFirst(DEPTH_SCALE).map(found -> found.captures().get("depth")).orElse(null));
        if (bias == null) throw new IllegalStateException("euclidean shadow distortion contract changed");
        return PackShadowParams.radial(glslMode(), bias, depth != null && depth > 0 ? depth : 0.2F);
    }

    /** Option-dependent validity check mirroring {@link #evaluateBias(String)} without live shadow distance. */
    private static boolean biasShapeValid(String expr) {
        var captures = BIAS_EXPR.captures(expr == null ? "" : expr);
        if (captures != null) {
            try {
                Float.parseFloat(captures.get("a"));
                Float.parseFloat(captures.get("b"));
                return true;
            } catch (NumberFormatException ignored) {
                // fall through to literal
            }
        }
        try {
            float bias = Float.parseFloat(expr);
            return bias >= 0 && bias < 1;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    /**
     * Evaluates {@code shadowMapBias = N - M / shadowDistance}. The
     * {@code shadowDistance} is the shadow camera half-plane in blocks, which the
     * ortho projection exposes directly ({@code m00 = 1/halfPlane}); falls back
     * to a typical 128 when the projection isn't available yet.
     */
    private static Float evaluateBias(String expr) {
        if (expr == null) return null;
        var captures = BIAS_EXPR.captures(expr);
        if (captures != null) {
            try {
                float a = Float.parseFloat(captures.get("a"));
                float b = Float.parseFloat(captures.get("b"));
                float bias = a - b / shadowDistance();
                return Math.max(0.5F, Math.min(0.95F, bias));
            } catch (NumberFormatException ignored) {
                // fall through to literal
            }
        }
        try {
            return Float.parseFloat(expr);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static Float number(String value) {
        if (value == null) return null;
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException failure) {
            return null;
        }
    }

    /** Current shadow camera half-plane in blocks, or a typical 128 fallback. */
    static int shadowDistance() {
        try {
            if (ShadowRenderer.PROJECTION != null) {
                float m00 = ShadowRenderer.PROJECTION.m00();
                if (m00 > 0.0F) {
                    int halfPlane = Math.round(1.0F / m00);
                    if (halfPlane >= 64)
                        return halfPlane;
                }
            }
            int v = IrisVideoSettings.getOverriddenShadowDistance(IrisVideoSettings.shadowDistance);
            if (v >= 64)
                return v;
        } catch (RuntimeException | LinkageError e) {
            // fall through
        }
        return 128;
    }
}
