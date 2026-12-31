package com.iridium126.createmanaindustry.client.render.shaderpack;

/**
 * Photon-style quartic shadow distortion:
 * {@code distortFactor = quartic_length(clip.xy) * SHADOW_DISTORTION + (1 - SHADOW_DISTORTION)}.
 * Detected by the {@code SHADOW_DISTORTION} define in the pack's settings;
 * depth scale comes from {@code SHADOW_DEPTH_SCALE} (default {@code 0.2}).
 */
final class QuarticShadowDistortion extends StructuralShadowDistortion {

    private static final SourcePattern DISTORTION = SourcePattern.of(
            "(?:#define|const float)\\s+SHADOW_DISTORTION\\s*[:=]?\\s*([-+]?[0-9]*\\.?[0-9]+)", "bias");
    private static final SourcePattern DEPTH = SourcePattern.of(
            "(?:#define|const float)\\s+SHADOW_DEPTH_SCALE\\s*[:=]?\\s*([-+]?[0-9]*\\.?[0-9]+)", "depth");
    private static final StructureRule RULE = StructureRule.all(
            StructureRule.anyText(DISTORTION));

    QuarticShadowDistortion() {
        super(RULE);
    }

    @Override
    public int glslMode() {
        return 1;
    }

    @Override
    public String displayName() {
        return "quartic (Photon SHADOW_DISTORTION)";
    }

    @Override
    public ShaderPackFamily family() {
        return ShaderPackFamily.PHOTON;
    }

    @Override
    protected PackShadowParams parameters(SourceView view, Bindings bindings) {
        var found = view.findFirst(DISTORTION).orElseThrow(
                () -> new IllegalStateException("quartic shadow distortion contract changed"));
        Float bias = parse(found.captures().get("bias"));
        if (bias == null) throw new IllegalStateException("quartic shadow distortion contract changed");
        // Depth defaults apply only when declared in the same source that defines DISTORTION.
        var depth = view.findIn(found.entry().path(), DEPTH, false);
        Float scale = depth.map(match -> parse(match.captures().get("depth"))).orElse(null);
        return PackShadowParams.radial(glslMode(), bias, scale != null ? scale : 0.2F);
    }

    private static Float parse(String value) {
        if (value == null) return null;
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException failure) {
            return null;
        }
    }
}
