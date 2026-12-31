package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.Optional;

/**
 * Kappa / Vanilla Plus shadow-map warp:
 * {@code factor = length(coord * scale) * bias + (1 - bias)}, {@code xy /= factor}, {@code z *= depthScale}.
 * Mode 7 carries {@code scale*bias} as the linear slope and {@code 1-bias} as the constant offset.
 */
final class ScaledRadialShadowDistortion extends StructuralShadowDistortion {
    private static final SourcePattern WARP = SourcePattern.of(
            "float\\s+calculateWarp\\s*\\(\\s*in\\s+vec2\\s+(\\w+)\\s*\\)\\s*\\{\\s*"
                    + "return\\s+length\\s*\\(\\s*\\1\\s*\\*\\s*([-+]?[0-9]*\\.?[0-9]+)\\s*\\)\\s*\\*\\s*(\\w+)\\s*\\+\\s*\\(\\s*1(?:\\.0)?\\s*-\\s*\\3\\s*\\)\\s*;\\s*\\}",
            "var", "scale", "biasName");
    private static final SourcePattern APPLY = SourcePattern.of(
            "(?:pos|gl_Position)\\.xy\\s*=\\s*shadowmapWarp\\s*\\(\\s*(?:pos|gl_Position)\\.xy(?:\\s*,\\s*[^)]*)?\\)\\s*;");
    private static final SourcePattern DEPTH = SourcePattern.of(
            "(?:pos|gl_Position)\\.z\\s*\\*=\\s*([A-Za-z_]\\w*|[-+]?[0-9]*\\.?[0-9]+)\\s*;", "depthValue");
    private static final SourcePattern DIVIDE = SourcePattern.of(
            "vec2\\s+shadowmapWarp\\s*\\([^)]*\\)\\s*\\{[^}]*return\\s+coord\\s*/\\s*distortion\\s*;");

    private static final StructureRule WARP_RULE = (view, state) -> {
        for (var entry : view.entries()) {
            var matcher = WARP.pattern().matcher(entry.code());
            while (matcher.find()) {
                Float scale = number(matcher.group(2));
                Float bias = view.numbers().get(matcher.group(3));
                if (scale == null || bias == null) continue;
                return Optional.of(state.with("scale", matcher.group(2)).with("biasName", matcher.group(3)));
            }
        }
        return Optional.empty();
    };
    private static final StructureRule RULE = StructureRule.all(
            WARP_RULE,
            StructureRule.anyText(APPLY),
            StructureRule.anyText(DIVIDE),
            StructureRule.anyText(DEPTH),
            StructureRule.where((view, bindings) ->
                    number(bindings.text("scale")) != null && number(bindings.text("scale")) > 0
                            && view.numbers().containsKey(bindings.text("biasName"))
                            && depth(view.numbers(), bindings.text("depthValue")) != null));

    ScaledRadialShadowDistortion() {
        super(RULE);
    }

    @Override
    public int glslMode() {
        return 7;
    }

    @Override
    public String displayName() {
        return "scaled radial (Kappa/Vanilla Plus shadowmapWarp)";
    }

    @Override
    protected PackShadowParams parameters(SourceView view, Bindings bindings) {
        Float scale = number(bindings.text("scale"));
        Float bias = view.numbers().get(bindings.text("biasName"));
        Float depth = depth(view.numbers(), bindings.text("depthValue"));
        if (scale == null || scale <= 0 || bias == null || bias <= 0 || bias >= 1 || depth == null || depth <= 0)
            throw new IllegalStateException("scaled radial shadow distortion contract changed");
        return new PackShadowParams(glslMode(), scale * bias, depth, 0.0F, 0.0F, 0.0F, 1.0F - bias);
    }

    private static Float depth(java.util.Map<String, Float> defines, String value) {
        if (value == null) return null;
        if (value.matches("[-+]?[0-9]*\\.?[0-9]+")) return number(value);
        return defines.get(value);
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
