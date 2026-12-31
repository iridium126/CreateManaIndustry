package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackFamily;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import com.iridium126.createmanaindustry.client.render.shaderpack.SourcePattern;
import com.iridium126.createmanaindustry.client.render.shaderpack.SourceView;
import com.iridium126.createmanaindustry.client.render.shaderpack.StructureRule;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Material interface contracts recognized by composed source-structure rules: the pack's entity
 * program chain must expose a tint varying assigned from {@code gl_Color} in the vertex stage and
 * consumed by the fragment stage; the tint variable is discovered from the effective merged
 * stages instead of a per-pack lookup table.
 */
public final class MaterialRules {
    private MaterialRules() {}

    public record Contract(boolean supported, boolean tileBodies) {}

    private record Rule(ShaderPackFamily family, boolean tileBodies, StructureRule structure) {}

    private static final Pattern ENTITY_VERTEX = Pattern.compile(
            "(?:^|/)(?:gbuffers_entities[^/]*\\.(?:vsh|vert)|programs/gbuffers_entities[^/]*\\.glsl)$");
    private static final Pattern ENTITY_FRAGMENT = Pattern.compile(
            "(?:^|/)gbuffers_entities[^/]*\\.(?:fsh|frag)$");
    private static final Pattern ASSIGN_GL_COLOR = Pattern.compile(
            "([A-Za-z_]\\w*)\\s*=\\s*(?:vec4\\s*\\(\\s*)?gl_Color\\b");
    private static final SourcePattern TINT_ASSIGNMENT = SourcePattern.of(
            "(?:varying|out)\\s+(?:flat\\s+)?vec4\\s+([A-Za-z_]\\w*)\\s*;[\\s\\S]*?\\b\\1\\s*=\\s*cmi_Tint\\s*;",
            "tint");

    private static final StructureRule TINT_INTERFACE = (view, state) ->
            tintInterface(view).isPresent() ? Optional.of(state) : Optional.empty();

    private static final List<Rule> RULES = List.of(
            rule(ShaderPackFamily.PHOTON, true),
            rule(ShaderPackFamily.BSL, true),
            rule(ShaderPackFamily.COMPLEMENTARY, false),
            rule(ShaderPackFamily.SOLAS, false),
            rule(ShaderPackFamily.SILDUR, false),
            rule(ShaderPackFamily.BLISS, false));

    private static Rule rule(ShaderPackFamily family, boolean tileBodies) {
        return new Rule(family, tileBodies,
                StructureRule.all(StructureRule.detectedFamily(family), TINT_INTERFACE));
    }

    public static Contract resolve(ShaderPackInventory inventory) {
        return resolve(SourceView.of(inventory));
    }

    static Contract resolve(SourceView view) {
        for (var rule : RULES) {
            if (rule.structure().matches(view)) return new Contract(true, rule.tileBodies());
        }
        return new Contract(false, false);
    }

    /** Legacy canonical-family query used by offline probes that do not hold an inventory. */
    public static boolean declaredSupported(String pack) {
        return rule(pack) != null;
    }

    public static boolean declaredTileBodies(String pack) {
        var rule = rule(pack);
        return rule != null && rule.tileBodies();
    }

    private static Rule rule(String pack) {
        var family = ShaderPackFamily.byId(pack);
        if (family == null) return null;
        for (var rule : RULES) if (rule.family() == family) return rule;
        return null;
    }

    /** Discovers the tint variable of the effective preprocessed, merged material interface. */
    public static Optional<String> tintVariable(ModelShaderOptimization.Stages stages) {
        if (stages.vertex() == null || stages.fragment() == null) return Optional.empty();
        var view = SourceView.ofNamedTexts(Map.of("vertex", stages.vertex(), "fragment", stages.fragment()));
        var found = view.findFirst(TINT_ASSIGNMENT);
        if (found.isEmpty()) return Optional.empty();
        String tint = found.get().captures().get("tint");
        if (tint == null) return Optional.empty();
        String declaration = "(?:varying|in)\\s+(?:flat\\s+)?vec4\\s+" + Pattern.quote(tint) + "\\s*;";
        if (!SourcePattern.of(declaration).matches(view.code("fragment"))) return Optional.empty();
        return Optional.of(tint);
    }

    private static Optional<String> tintInterface(SourceView view) {
        var vertex = canonicalEntry(view, ENTITY_VERTEX);
        var fragment = canonicalEntry(view, ENTITY_FRAGMENT);
        if (vertex.isEmpty() || fragment.isEmpty()) return Optional.empty();
        String vertexCode = view.includeClosureCode(vertex.get().path());
        String fragmentCode = view.includeClosureCode(fragment.get().path());
        Matcher assignment = ASSIGN_GL_COLOR.matcher(vertexCode);
        while (assignment.find()) {
            String tint = assignment.group(1);
            if (declares(vertexCode, "out", tint) && declares(fragmentCode, "in", tint)) return Optional.of(tint);
        }
        return Optional.empty();
    }

    private static boolean declares(String code, String direction, String tint) {
        String qualifiers = direction.equals("out") ? "(?:varying|out)" : "(?:varying|in)";
        return Pattern.compile(qualifiers + "\\s+(?:flat\\s+)?vec4\\s+" + Pattern.quote(tint) + "\\s*;")
                .matcher(code).find();
    }

    private static Optional<SourceView.Entry> canonicalEntry(SourceView view, Pattern name) {
        SourceView.Entry best = null;
        int bestRank = Integer.MAX_VALUE;
        for (var entry : view.entries()) {
            if (!name.matcher(entry.path()).find()) continue;
            int rank = entry.path().startsWith("world0/") ? 0 : entry.path().indexOf('/') < 0 ? 1 : 2;
            if (rank < bestRank) {
                best = entry;
                bestRank = rank;
            }
        }
        return Optional.ofNullable(best);
    }
}
