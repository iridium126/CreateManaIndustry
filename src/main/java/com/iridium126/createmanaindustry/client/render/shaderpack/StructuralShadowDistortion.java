package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.List;

/** Shared rule evaluator for source-structure recognized shadow distortion conventions. */
abstract class StructuralShadowDistortion implements ShadowDistortionConvention {
    private final StructureRule rule;

    protected StructuralShadowDistortion(StructureRule rule) {
        this.rule = rule;
    }

    protected abstract PackShadowParams parameters(SourceView view, Bindings bindings);

    @Override
    public boolean detects(List<String> texts) {
        return detects(SourceView.ofTexts(texts));
    }

    @Override
    public boolean detects(SourceView view) {
        return rule.matches(view);
    }

    @Override
    public PackShadowParams resolve(List<String> texts) {
        return resolve(SourceView.ofTexts(texts));
    }

    @Override
    public PackShadowParams resolve(SourceView view) {
        var bindings = rule.match(view).orElseThrow(
                () -> new IllegalStateException(displayName() + " contract changed"));
        return parameters(view, bindings);
    }
}
