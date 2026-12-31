package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.*;
import java.util.regex.Pattern;

/** Structural scene contracts detected by {@link SceneRules}; no pack-name matching. */
public record NativeSceneContract(String family, String id, int buffer, int compositeIndex, String readerPath,
        String readPattern, String operationPattern, float gamma, boolean alphaBlendEncoding, boolean hdr,
        WorldEffectContract effects, boolean linearRadiance) {
    public NativeSceneContract(String family, String id, int buffer, int compositeIndex, String readerPath,
            String readPattern, String operationPattern, float gamma, boolean alphaBlendEncoding, boolean hdr,
            WorldEffectContract effects) {
        this(family, id, buffer, compositeIndex, readerPath, readPattern, operationPattern, gamma,
                alphaBlendEncoding, hdr, effects, false);
    }

    public record Resolution(NativeSceneContract selected, List<NativeSceneContract> variants, String reason) {
        public Resolution { variants = List.copyOf(variants); }
    }

    record Match(NativeSceneContract contract, int priority) {}

    public boolean writesLinearRadiance() {
        return linearRadiance;
    }

    public boolean acceptsActiveSource(String source) {
        String code = ShaderPackInventory.code(source);
        return matches(code, "uniform\\s+sampler2D\\s+colortex" + buffer + "\\s*;")
                && matches(code, readPattern) && matches(code, operationPattern);
    }

    public float gammaForAlphaBlend(double value) {
        return alphaBlendEncoding ? (value == 0 ? 2 : 1) : gamma;
    }

    public float effectiveGamma() {
        return gammaForAlphaBlend(ActivePackOptions.doubleValue(PackOptionBindings.ALPHA_BLEND));
    }

    public String evidence() {
        return readerPath + " -> colortex" + buffer + "; "
                + (alphaBlendEncoding ? "effective ALPHA_BLEND encoding" : "gamma=" + gamma);
    }

    public static List<NativeSceneContract> detect(ShaderPackInventory inventory) {
        return scan(inventory).stream().map(Match::contract).toList();
    }

    public static Resolution resolve(ShaderPackInventory inventory) {
        return resolveMatches(scan(inventory));
    }

    static Resolution resolveMatches(List<Match> matches) {
        if (matches.isEmpty())
            return new Resolution(null, List.of(), "native scene/exposure semantics unproven; depth-aware display-space composition");
        var families = matches.stream().map(match -> match.contract().family()).distinct().toList();
        if (families.size() > 1) return new Resolution(null, List.of(), "ambiguous native scene contracts");
        var ordered = matches.stream().sorted(Comparator.comparingInt(Match::priority).reversed()).toList();
        var primary = ordered.getFirst().contract();
        boolean compatible = ordered.stream().allMatch(match -> sameWorldContract(primary, match.contract()));
        if (!compatible)
            return new Resolution(null, List.of(), "ambiguous native scene variants for family " + primary.family());
        return new Resolution(primary, ordered.stream().map(Match::contract).toList(), "");
    }

    private static List<Match> scan(ShaderPackInventory inventory) {
        var view = SourceView.of(inventory);
        var matches = new ArrayList<Match>();
        for (var rule : SceneRules.ALL) {
            var bindings = rule.structure().match(view);
            if (bindings.isEmpty()) continue;
            try {
                int buffer = bindings.get().integer("buffer");
                if (textureOverridden(inventory, buffer)) continue;
                matches.add(new Match(rule.contract(bindings.get()), rule.priority()));
            } catch (RuntimeException invalidCaptures) {
                // fail closed: malformed or incomplete structural captures expose no contract
            }
        }
        return matches;
    }

    private static boolean textureOverridden(ShaderPackInventory inventory, int buffer) {
        var overrides = Pattern.compile("(?m)^\\s*texture\\.composite\\.colortex" + buffer + "\\s*=([^\\r\\n]*)")
                .matcher(inventory.source("shaders.properties"));
        while (overrides.find())
            if (!overrides.group(1).contains("TEXTURE_3D")) return true;
        return false;
    }

    private static boolean sameWorldContract(NativeSceneContract a, NativeSceneContract b) {
        return a.buffer() == b.buffer() && Float.compare(a.gamma(), b.gamma()) == 0
                && a.alphaBlendEncoding() == b.alphaBlendEncoding() && a.hdr() == b.hdr()
                && a.writesLinearRadiance() == b.writesLinearRadiance() && a.effects().equals(b.effects());
    }

    private static boolean matches(String source, String pattern) {
        return Pattern.compile(pattern, Pattern.DOTALL).matcher(source).find();
    }
}
