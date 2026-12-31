package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.List;

/**
 * One shaderpack's shadow-map distortion convention. The mist Tyndall sampling
 * must remap shadow clip coords exactly like the pack's own {@code shadow.vsh},
 * so each convention knows how to detect itself in the pack's shaders and
 * resolve its parameters.
 * <p>
 * To adapt a new pack, implement this interface and register the instance in
 * {@link ShadowDistortionRegistry}, then add a matching GLSL branch for the new
 * {@link #glslMode()} in {@code distort_shadow_space} (mist_volumetric_iris.fsh).
 */
public interface ShadowDistortionConvention {

    /** GLSL mode id consumed by {@code distort_shadow_space} in the shader. */
    int glslMode();

    /** Short human-readable name for logging. */
    String displayName();

    /** Pack family owning this convention for option-family resolution; null for shared conventions. */
    default ShaderPackFamily family(){return null;}

    /** Pure source-shape detection; must not read options, Iris state or live shadow distance. */
    boolean detects(List<String> texts);

    /** Resolves effective parameters for an already-detected convention. */
    PackShadowParams resolve(List<String> texts);

    /** View-based detection used by the registry so one masked source view serves all conventions. */
    default boolean detects(SourceView view) {
        return detects(view.entries().stream().map(SourceView.Entry::raw).toList());
    }

    default PackShadowParams resolve(SourceView view) {
        return resolve(view.entries().stream().map(SourceView.Entry::raw).toList());
    }
}
