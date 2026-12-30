package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import java.util.function.Function;

/**
 * Render-thread staging only. A consumer takes exclusive ownership of the linked
 * program and still owns its uniforms, validation, buffers and teardown.
 */
public enum StormComputePrograms {
    DISPLAY("display.comp"), POSE("pose_cache.comp"),
    PROJECTION("storm_projection.comp"), MOTION("spatial/motion_publication.comp"),
    BVH("spatial/bvh.comp"), INTERACTION("storm_interaction.comp"),
    SHADOW_PREPARE("model_shadow_prepare.comp"), SHADOW_COLLECT("model_shadow_collect.comp"),
    SHADOW_FINISH("model_shadow_finish.comp"), BODY_TILES("storm_body_tiles.comp");

    private static final StormComputePrograms[] ORDER = values();
    private final String path;
    private GpuShaderCompiler.Compilation pending;
    private int ready;
    private boolean attempted;

    StormComputePrograms(String path) { this.path = path; }

    private String source(Function<String,String> loader) {
        return "#version 450 core\n" + (this == DISPLAY ? DisplayParameters.prelude() : "")
                + ParticlePrograms.commonPrelude() + loader.apply(path);
    }

    boolean needed(boolean nativeBackend, boolean shadows) {
        return switch (this) {
            case PROJECTION -> nativeBackend;
            case MOTION, BVH -> !nativeBackend;
            case SHADOW_PREPARE, SHADOW_COLLECT, SHADOW_FINISH -> shadows;
            default -> true;
        };
    }

    // One compiler step per frame. Optional kernels cannot prevent core publication.
    static void advance(boolean nativeBackend, boolean shadows) {
        for (var kernel : ORDER) {
            if (kernel.attempted || !kernel.needed(nativeBackend, shadows)) continue;
            try {
                if (kernel.pending == null)
                    kernel.pending = GpuShaderCompiler.beginCompute(kernel.path, kernel.source(ParticlePrograms::loadParticlePlain));
                if (!kernel.pending.poll()) return;
                kernel.ready = kernel.pending.take();
            } catch (RuntimeException | LinkageError failure) {
                CreateManaIndustry.LOGGER.warn("Storm precompile failed for {}, retrying on demand", kernel.path, failure);
            }
            kernel.attempted = true;
            kernel.closePending();
            return;
        }
    }

    public int acquire() {
        attempted = true;
        if (ready != 0) {
            int program = ready;
            ready = 0;
            return program;
        }
        if (pending == null) return GpuShaderCompiler.compute(path, source(ParticlePrograms::loadParticlePlain));
        try { return pending.finish(); }
        finally { closePending(); }
    }

    // Injected sources (driver tests and replay) must never reuse live resource programs.
    int acquire(Function<String,String> override) {
        return override == null ? acquire() : GpuShaderCompiler.compute(path, source(override));
    }

    private void closePending() {
        if (pending != null) pending.close();
        pending = null;
    }

    static void invalidate() {
        for (var kernel : ORDER) {
            kernel.closePending();
            GpuPrograms.delete(kernel.ready);
            kernel.ready = 0;
            kernel.attempted = false;
        }
    }
}
