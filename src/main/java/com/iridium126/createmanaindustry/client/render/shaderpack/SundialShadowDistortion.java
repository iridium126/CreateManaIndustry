package com.iridium126.createmanaindustry.client.render.shaderpack;

/**
 * Sundial Lite (GeForceLegend) shadow distortion — a logarithmic length
 * compression whose result is written into a tiled shadow atlas:
 * <pre>
 * // shadow.vsh (clip space):
 * float f = log(S / clipLengthInv + 1) / log(S + 1);   // S = distortionStrength
 * gl_Position.xy *= clipLengthInv * f * 0.5;
 * gl_Position.xy += 0.5 + tileOffset;                  // GPU viewport halves this
 * gl_Position.z *= 0.2;
 * // libs/Shadow.glsl sampling side (screen space), opaque tile:
 * shadowCoord.xy = dir * f * 0.25 + 0.75;
 * </pre>
 * The vertex path adds its {@code 0.5} in <em>clip</em> space, which the
 * viewport transform halves — so both sides agree on the opaque tile centre
 * {@code (0.75, 0.5)}: {@code screen.xy = dir*f*0.25 + 0.75}. Depth stores
 * {@code ndcZ*0.1 + 0.5}, i.e. the familiar clip-space scale of 0.2. In the
 * mist shader's clip-space convention ({@code distort_shadow_space} followed
 * by the caller's {@code *0.5 + 0.5}) that is {@code dir*f*0.5 + 0.5} with
 * {@code ShadowDepthScale = 0.2} (GLSL mode 4).
 * <p>
 * {@code S = exp(SHADOW_DISTORTION_STRENGTH) - 1}; the shipped default is
 * {@code 4.0}, so S is about 53.6.
 */
final class SundialShadowDistortion extends StructuralShadowDistortion {

    /** The exact distortion expression shape shared by shadow.vsh and libs/Shadow.glsl. */
    private static final SourcePattern SIGNATURE = SourcePattern.of(
            "log\\s*\\(\\s*distortionStrength\\s*/\\s*clipLengthInv\\s*\\+\\s*1\\.0\\s*\\)"
                    + "\\s*/\\s*log\\s*\\(\\s*distortionStrength\\s*\\+\\s*1\\.0\\s*\\)");
    private static final SourcePattern STRENGTH = SourcePattern.of(
            "#define\\s+SHADOW_DISTORTION_STRENGTH\\s*([-+]?[0-9]*\\.?[0-9]+)", "strength");
    /** The pack's unconditional {@code gl_Position.z *= 0.2} in shadow.vsh. */
    private static final SourcePattern DEPTH = SourcePattern.of(
            "gl_Position\\.z\\s*\\*=\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*;", "zScale");
    private static final float DEFAULT_Z_SCALE = 0.2F;
    private static final StructureRule RULE = StructureRule.all(
            StructureRule.anyText(SIGNATURE),
            StructureRule.anyText(STRENGTH),
            StructureRule.where((view, bindings) -> number(bindings.text("strength")) != null));

    SundialShadowDistortion() {
        super(RULE);
    }

    @Override
    public int glslMode() {
        return 4;
    }

    @Override
    public String displayName() {
        return "log-tile (Sundial SHADOW_DISTORTION_STRENGTH)";
    }

    @Override
    public ShaderPackFamily family() {
        return ShaderPackFamily.SUNDIAL_LITE;
    }

    @Override
    protected PackShadowParams parameters(SourceView view, Bindings bindings) {
        Float strength = number(bindings.text("strength"));
        if (strength == null) throw new IllegalStateException("sundial shadow distortion contract changed");
        Float zScale = view.findFirst(DEPTH).map(found -> number(found.captures().get("zScale"))).orElse(null);
        float s = (float) (Math.exp(strength) - 1.0);
        return PackShadowParams.radial(glslMode(), s, zScale != null ? zScale : DEFAULT_Z_SCALE);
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
