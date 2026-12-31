package com.iridium126.createmanaindustry.client.render.shaderpack;

/**
 * Sildur's Vibrant Shaders logarithmic shadow distortion ({@code shaders/shaders.settings} + {@code shadow.vsh}):
 * <pre>
 * const float k = 1.801;
 * const float shadowDistance = 110.0;
 * #define Nearshadowplane 0.05
 * #define Farshadowplane 0.8
 * float a = exp(Nearshadowplane);
 * float b = (exp(Farshadowplane) - a) * shadowDistance / 128.0;
 * float distortion = log(length(shadowpos.xy) * b + a) * k;
 * return shadowpos.xy / distortion;
 * position.z /= 6.0;
 * </pre>
 * Shares GLSL mode 3 with Bliss: both divide xy by {@code log(len * b + a) * k}
 * and compress depth via {@code z /= 6}.
 * <p>
 * {@code Nearshadowplane}, {@code Farshadowplane} and {@code shadowDistance} are
 * user-configurable Iris options; the live effective values are read through
 * {@link ActivePackOptions} with the shipped literals as fallback. {@code k} is
 * not an option and is parsed from source.
 */
final class SildurShadowDistortion extends StructuralShadowDistortion {

    /** The distortion application inside {@code utilShadowDistortion}. */
    private static final SourcePattern DISTORTION = SourcePattern.of(
            "float\\s+distortion\\s*=\\s*log\\s*\\(\\s*length\\s*\\([^)]*\\)\\s*\\*\\s*b\\s*\\+\\s*a\\s*\\)\\s*\\*\\s*k\\s*;");
    private static final SourcePattern RETURN_DIV = SourcePattern.of(
            "return\\s+shadowpos\\.xy\\s*/\\s*distortion\\s*;");
    private static final SourcePattern APPLY = SourcePattern.of(
            "position\\.xy\\s*=\\s*utilShadowDistortion\\s*\\(\\s*position\\.xy\\s*\\)\\s*;");
    /** {@code position.z /= N} — depth scale is 1/N. */
    private static final SourcePattern DEPTH = SourcePattern.of(
            "position\\.z\\s*/=\\s*([-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)\\s*;", "depthDivisor");
    private static final SourcePattern EXP_A = SourcePattern.of(
            "float\\s+a\\s*=\\s*exp\\s*\\(\\s*Nearshadowplane\\s*\\)\\s*;");
    private static final SourcePattern EXP_B = SourcePattern.of(
            "float\\s+b\\s*=\\s*\\(\\s*exp\\s*\\(\\s*Farshadowplane\\s*\\)\\s*-\\s*a\\s*\\)\\s*\\*\\s*shadowDistance\\s*/\\s*([-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)\\s*;",
            "scaleDivisor");
    private static final SourcePattern NEAR = SourcePattern.of(
            "#define\\s+Nearshadowplane\\s+([-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)", "near");
    private static final SourcePattern FAR = SourcePattern.of(
            "#define\\s+Farshadowplane\\s+([-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)", "far");
    private static final SourcePattern SHADOW_DISTANCE = SourcePattern.of(
            "const\\s+float\\s+shadowDistance\\s*=\\s*([-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)\\s*;", "shadowDistance");
    private static final SourcePattern K = SourcePattern.of(
            "const\\s+float\\s+k\\s*=\\s*([-+]?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)\\s*;", "k");
    private static final StructureRule RULE = StructureRule.all(
            StructureRule.anyText(DISTORTION),
            StructureRule.anyText(RETURN_DIV),
            StructureRule.anyText(APPLY),
            StructureRule.anyText(EXP_A),
            StructureRule.anyText(EXP_B),
            StructureRule.anyText(DEPTH),
            StructureRule.anyText(K),
            StructureRule.anyText(SHADOW_DISTANCE),
            StructureRule.anyText(NEAR),
            StructureRule.anyText(FAR),
            StructureRule.where((view, bindings) -> valid(bindings)));

    SildurShadowDistortion() {
        super(RULE);
    }

    private static boolean valid(Bindings bindings) {
        Float k = number(bindings.text("k"));
        Float shadowDistance = number(bindings.text("shadowDistance"));
        Float near = number(bindings.text("near"));
        Float far = number(bindings.text("far"));
        Float depthDivisor = number(bindings.text("depthDivisor"));
        Float scaleDivisor = number(bindings.text("scaleDivisor"));
        return k != null && shadowDistance != null && near != null && far != null
                && depthDivisor != null && depthDivisor > 0 && scaleDivisor != null && scaleDivisor != 0;
    }

    @Override
    public int glslMode() {
        return 3;
    }

    @Override
    public String displayName() {
        return "logarithmic (Sildur Nearshadowplane/Farshadowplane)";
    }

    @Override
    public ShaderPackFamily family() {
        return ShaderPackFamily.SILDUR;
    }

    @Override
    protected PackShadowParams parameters(SourceView view, Bindings bindings) {
        if (!valid(bindings)) throw new IllegalStateException("sildur shadow distortion contract changed");
        float k = number(bindings.text("k"));
        float shippedDistance = number(bindings.text("shadowDistance"));
        float shippedNear = number(bindings.text("near"));
        float shippedFar = number(bindings.text("far"));
        float depthDivisor = number(bindings.text("depthDivisor"));
        float scaleDivisor = number(bindings.text("scaleDivisor"));
        float near = (float) ActivePackOptions.doubleValue(PackOptionBindings.NEAR_SHADOW_PLANE.key(), shippedNear);
        float far = (float) ActivePackOptions.doubleValue(PackOptionBindings.FAR_SHADOW_PLANE.key(), shippedFar);
        float distance = (float) ActivePackOptions.doubleValue(PackOptionBindings.SHADOW_DISTANCE.key(), shippedDistance);
        float a = (float) Math.exp(near);
        float b = (float) ((Math.exp(far) - a) * distance / scaleDivisor);
        return new PackShadowParams(glslMode(), k, 1.0F / depthDivisor, k, a, b, 1.0F);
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
