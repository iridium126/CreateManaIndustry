package com.iridium126.createmanaindustry.client.render.shaderpack;

/**
 * Bliss-style logarithmic shadow distortion ({@code shaders/lib/Shadow_Params.glsl}):
 * <pre>
 * const float k  = 1.8;
 * const float d0 = 0.04 + max(64.0 - shadowDistance, 0.0)/64.0 * 0.26;
 * const float d1 = 0.61;
 * float a = exp(d0);
 * float b = (exp(d1) - a) * 150./128.0;
 * distortFactor = log(length(p.xy) * b + a) * k;   p.xy /= distortFactor;
 * </pre>
 * with {@code shadow.vsh} additionally compressing depth via {@code gl_Position.z /= 6.0}
 * (so the mist shader's z scale is {@code 1/6}). Gated by
 * {@code #define DISTORT_SHADOWMAP} in {@code lib/settings.glsl}, which ships enabled.
 * <p>
 * {@code k} and {@code d1} are plain literals and are parsed from the pack with
 * fallback to the shipped defaults; {@code d0}'s clamp expression is replicated
 * from its literal pieces against the live shadow distance.
 * <p>
 * The user-facing {@code DISTANT_HORIZONS_SHADOWMAP} option {@code #undef}s
 * {@code DISTORT_SHADOWMAP} at compile time, turning the xy compression off
 * while the unconditional {@code gl_Position.z /= 6} stays; the persisted option
 * file is consulted ({@link ActivePackOptions}) and the resolver degrades to
 * mode 0 carrying only the z scale.
 */
final class LogShadowDistortion extends StructuralShadowDistortion {

    /** The exact distortion expression shape in {@code BiasShadowProjection}. */
    private static final SourcePattern SIGNATURE = SourcePattern.of(
            "log\\s*\\(\\s*length\\s*\\([^)]*\\)\\s*\\*\\s*b\\s*\\+\\s*a\\s*\\)\\s*\\*\\s*k");
    /** The distortion gate define in {@code lib/settings.glsl} (must be active). */
    private static final SourcePattern ENABLED = SourcePattern.of(
            "(?m)^\\s*#define\\s+DISTORT_SHADOWMAP\\b");
    private static final SourcePattern K = SourcePattern.of(
            "const\\s+float\\s+k\\s*=\\s*([0-9.eE+-]+)\\s*;", "k");
    private static final SourcePattern D1 = SourcePattern.of(
            "const\\s+float\\s+d1\\s*=\\s*([0-9.eE+-]+)\\s*;", "d1");
    private static final SourcePattern D0 = SourcePattern.of(
            "const\\s+float\\s+d0\\s*=\\s*([0-9.]+)\\s*\\+\\s*max\\s*\\(\\s*([0-9.]+)\\s*-\\s*shadowDistance\\s*,\\s*[0-9.]+\\s*\\)\\s*/\\s*([0-9.]+)\\s*\\*\\s*([0-9.]+)\\s*;",
            "d0Base", "d0Threshold", "d0Divisor", "d0Slope");
    private static final SourcePattern B_SCALE = SourcePattern.of(
            "float\\s+b\\s*=\\s*\\(\\s*exp\\s*\\(\\s*d1\\s*\\)\\s*-\\s*a\\s*\\)\\s*\\*\\s*([0-9.]+)\\s*/\\s*([0-9.]+)\\s*;",
            "bNumerator", "bDenominator");
    /** {@code gl_Position.z /= N} in the pack's shadow.vsh. */
    private static final SourcePattern DEPTH = SourcePattern.of(
            "gl_Position\\.z\\s*/=\\s*([0-9.]+)\\s*;", "depthDivisor");
    private static final StructureRule RULE = StructureRule.all(
            StructureRule.anyText(SIGNATURE),
            StructureRule.anyText(ENABLED),
            StructureRule.anyText(K),
            StructureRule.anyText(D1),
            StructureRule.anyText(D0),
            StructureRule.anyText(B_SCALE),
            StructureRule.anyText(DEPTH),
            StructureRule.where((view, bindings) -> valid(bindings)));

    LogShadowDistortion() {
        super(RULE);
    }

    private static boolean valid(Bindings bindings) {
        Float k = number(bindings.text("k"));
        Float d1 = number(bindings.text("d1"));
        Float d0Base = number(bindings.text("d0Base"));
        Float d0Threshold = number(bindings.text("d0Threshold"));
        Float d0Divisor = number(bindings.text("d0Divisor"));
        Float d0Slope = number(bindings.text("d0Slope"));
        Float bNumerator = number(bindings.text("bNumerator"));
        Float bDenominator = number(bindings.text("bDenominator"));
        Float depthDivisor = number(bindings.text("depthDivisor"));
        return k != null && d1 != null && d0Base != null && d0Threshold != null && d0Divisor != null
                && d0Slope != null && bNumerator != null && bDenominator != null && bDenominator != 0
                && depthDivisor != null && depthDivisor > 0;
    }

    @Override
    public int glslMode() {
        return 3;
    }

    @Override
    public String displayName() {
        return "logarithmic (Bliss BiasShadowProjection)";
    }

    @Override
    public ShaderPackFamily family() {
        return ShaderPackFamily.BLISS;
    }

    @Override
    protected PackShadowParams parameters(SourceView view, Bindings bindings) {
        if (!valid(bindings)) throw new IllegalStateException("log shadow distortion contract changed");
        float k = number(bindings.text("k"));
        float d1 = number(bindings.text("d1"));
        float d0Base = number(bindings.text("d0Base"));
        float d0Threshold = number(bindings.text("d0Threshold"));
        float d0Divisor = number(bindings.text("d0Divisor"));
        float d0Slope = number(bindings.text("d0Slope"));
        float bNumerator = number(bindings.text("bNumerator"));
        float bDenominator = number(bindings.text("bDenominator"));
        float depthDivisor = number(bindings.text("depthDivisor"));
        // d0's clamp only bites when the shadow distance sits below its threshold,
        // which never happens for typical setups — replicate it anyway so short
        // shadow distances match the pack exactly.
        float sd = EuclideanShadowDistortion.shadowDistance();
        float d0 = d0Base + Math.max(d0Threshold - sd, 0.0F) / d0Divisor * d0Slope;
        float a = (float) Math.exp(d0);
        float b = (float) ((Math.exp(d1) - a) * bNumerator / bDenominator);
        float zScale = 1.0F / depthDivisor;

        if (ActivePackOptions.isEnabled(PackOptionBindings.DISTANT_HORIZONS_SHADOWMAP))
            return PackShadowParams.radial(0, 1.0F, zScale);

        return new PackShadowParams(glslMode(), k, zScale, k, a, b, 1.0F);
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
