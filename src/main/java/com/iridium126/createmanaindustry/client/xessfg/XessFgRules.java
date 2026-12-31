package com.iridium126.createmanaindustry.client.xessfg;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackFamily;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import com.iridium126.createmanaindustry.client.render.shaderpack.SourceView;
import com.iridium126.createmanaindustry.client.render.shaderpack.StructureRule;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Frame-generation source identity rules. Each rule composes structural predicates over the pack
 * sources; family detection and DLSS recipe discovery iterate these rules instead of catalog
 * anchor fields or enum switches.
 */
public final class XessFgRules {
    private XessFgRules() {}

    public record Rule(XessFgPack identity, ShaderPackFamily family, StructureRule structure) {}

    private static final List<Rule> RULES = List.of(
            rule(XessFgPack.PHOTON, ShaderPackFamily.PHOTON,
                    StructureRule.file("program/gbuffers_all_solid.vsh", "clip_pos\\.xy \\+= taa_offset")),
            rule(XessFgPack.COMPLEMENTARY, ShaderPackFamily.COMPLEMENTARY,
                    StructureRule.file("program/final.glsl", "WATER_REFRACTION_INTENSITY")),
            rule(XessFgPack.BSL, ShaderPackFamily.BSL,
                    StructureRule.file("program/composite5.glsl", "void UnderwaterDistort")),
            rule(XessFgPack.SOLAS, ShaderPackFamily.SOLAS,
                    StructureRule.file("lib/antialiasing/jitter.glsl", "offset \\*= 0.5")),
            rule(XessFgPack.SILDUR, ShaderPackFamily.SILDUR,
                    StructureRule.file("final.fsh", "fake_refract")),
            rule(XessFgPack.BLISS, ShaderPackFamily.BLISS,
                    StructureRule.file("lib/TAA_jitter.glsl", "const vec2\\[8] offsets")),
            rule(XessFgPack.ITERATION, ShaderPackFamily.ITERATION,
                    StructureRule.file("shaders.properties", "uniform\\.vec2\\.taaJitter")),
            rule(XessFgPack.ITERATION_RP, ShaderPackFamily.ITERATION_RP,
                    StructureRule.file("shaders.properties", "taaJitterIndex \\* 0\\.754877666")),
            rule(XessFgPack.SUNDIAL, ShaderPackFamily.SUNDIAL_LITE,
                    StructureRule.file("programs/composite/Composite14.frag", "DISTORTION_STRENGTH")));

    private static Rule rule(XessFgPack identity, ShaderPackFamily family, StructureRule... requirements) {
        return new Rule(identity, family, StructureRule.all(requirements));
    }

    public static List<Rule> rules() {
        return RULES;
    }

    /** Identity declared for a structural pack family, or null when no XeSS contract exists. */
    public static XessFgPack identity(ShaderPackFamily family) {
        var rule = ruleFor(family);
        return rule == null ? null : rule.identity();
    }

    public static boolean matches(ShaderPackFamily family, ShaderPackInventory inventory) {
        var rule = ruleFor(family);
        return rule != null && rule.structure().matches(SourceView.of(inventory));
    }

    /** Rules matching the inventory, in family-declaration order (diagnostics keep stable listing). */
    public static List<XessFgPack> detect(ShaderPackInventory inventory) {
        var view = SourceView.of(inventory);
        var matches = new ArrayList<XessFgPack>();
        for (var rule : RULES)
            if (rule.structure().matches(view)) matches.add(rule.identity());
        return matches;
    }

    /** Every frame-generation identity in enum order, derived from the rule registry. */
    public static List<XessFgPack> identities() {
        return RULES.stream().map(Rule::identity).sorted(Comparator.comparingInt(Enum::ordinal)).toList();
    }

    private static Rule ruleFor(ShaderPackFamily family) {
        for (var rule : RULES) if (rule.family() == family) return rule;
        return null;
    }
}
