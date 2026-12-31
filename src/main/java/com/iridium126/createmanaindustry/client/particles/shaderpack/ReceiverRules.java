package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackFamily;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import com.iridium126.createmanaindustry.client.render.shaderpack.SourceView;
import com.iridium126.createmanaindustry.client.render.shaderpack.StructureRule;
import java.util.ArrayList;
import java.util.List;

/**
 * Material/shadow-receiver contracts recognized by composed source-structure rules. The forward
 * receiver shape is matched from its function declarations; deferred-only families expose their
 * reason as a non-forward rule keyed by structural family detection.
 */
public final class ReceiverRules {
    private ReceiverRules() {}

    public record VisibilityRule(String name, String type, String value, boolean required, boolean onlyWhenShadowSampled) {}

    public record ForwardReceiver(String lightingFunction, List<VisibilityRule> rules) {
        public ForwardReceiver { rules = List.copyOf(rules); }
    }

    public record Rule(StructureRule structure, String family, boolean forward, String reason,
            ForwardReceiver forwardContract) {}

    private static final StructureRule BSL_DIRECT = StructureRule.all(
            StructureRule.file("lib/lighting/forwardLighting.glsl", "void\\s+GetLighting\\s*\\("),
            StructureRule.file("lib/lighting/shadows.glsl", "vec3\\s+GetShadow\\s*\\("),
            StructureRule.file("lib/lighting/shadows.glsl", "vec3\\s+GetSubsurfaceShadow\\s*\\("),
            StructureRule.file("lib/lighting/shadows.glsl", "float\\s+GetCloudShadow\\s*\\("));
    private static final ForwardReceiver BSL_FORWARD = new ForwardReceiver("GetLighting", List.of(
            new VisibilityRule("GetShadow", "vec3", "vec3(1.0)", true, true),
            new VisibilityRule("GetSubsurfaceShadow", "vec3", "vec3(1.0)", false, true),
            new VisibilityRule("GetCloudShadow", "float", "1.0", false, false)));

    private static final List<Rule> RULES = List.of(
            new Rule(StructureRule.any(BSL_DIRECT, StructureRule.detectedFamily(ShaderPackFamily.BSL)),
                    ShaderPackFamily.BSL.id(), true,
                    "native forward visibility functions; directional lighting retained", BSL_FORWARD),
            nonForward(ShaderPackFamily.PHOTON, "deferred receiver coverage/depth channel not implemented"),
            nonForward(ShaderPackFamily.COMPLEMENTARY, "native directional/visibility split not verified"),
            nonForward(ShaderPackFamily.SOLAS, "native fake-shadow/cloud branches not verified"),
            nonForward(ShaderPackFamily.SILDUR, "native angular shadow term not separated from visibility"),
            nonForward(ShaderPackFamily.BLISS, "deferred receiver coverage/depth channel not implemented"),
            nonForward(ShaderPackFamily.ITERATION, "deferred and transparent receiver contract not verified"),
            nonForward(ShaderPackFamily.ITERATION_RP, "deferred and transparent receiver contract not verified"),
            nonForward(ShaderPackFamily.SUNDIAL_LITE, "deferred receiver coverage/depth channel not implemented"));

    private static Rule nonForward(ShaderPackFamily family, String reason) {
        return new Rule(StructureRule.detectedFamily(family), family.id(), false, reason, null);
    }

    public static ShadowReceiverContract resolve(ShaderPackInventory inventory) {
        return resolve(SourceView.of(inventory));
    }

    static ShadowReceiverContract resolve(SourceView view) {
        var matches = new ArrayList<Rule>();
        for (var rule : RULES) if (rule.structure().matches(view)) matches.add(rule);
        if (matches.size() > 1)
            return new ShadowReceiverContract(ShadowReceiverContract.UNKNOWN, false,
                    "ambiguous structural receiver contracts: "
                            + matches.stream().map(Rule::family).toList());
        if (matches.size() == 1) {
            var match = matches.getFirst();
            return new ShadowReceiverContract(match.family(), match.forward(), match.reason());
        }
        var families = view.families();
        if (families.size() > 1)
            return new ShadowReceiverContract(ShadowReceiverContract.UNKNOWN, false,
                    "ambiguous structural receiver contracts: "
                            + families.stream().map(ShaderPackFamily::id).toList());
        return new ShadowReceiverContract(ShadowReceiverContract.UNKNOWN, false,
                "source inventory does not match a structural receiver contract");
    }

    /** Returns the rewrite rules for a forward family, or null when none is declared. */
    public static ForwardReceiver forwardContract(String familyOrPack) {
        if (familyOrPack == null) return null;
        for (var rule : RULES)
            if (rule.family().equals(familyOrPack) && rule.forwardContract() != null)
                return rule.forwardContract();
        return null;
    }
}
