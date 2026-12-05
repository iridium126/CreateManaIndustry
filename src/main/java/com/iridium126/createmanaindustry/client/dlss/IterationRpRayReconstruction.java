package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.render.shaderpack.IterationRpRtxContract;
import com.iridium126.createmanaindustry.mixin.iris.DlssIrisAccess;
import com.iridium126.createmanaindustry.mixin.iris.NativeSkyPipelineAccess;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.function.Consumer;
import net.irisshaders.iris.gl.image.GlImage;
import net.irisshaders.iris.targets.RenderTargets;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL45.*;

/** IterationRP guide capture. The stock lighting buffers remain available until NGX succeeds. */
final class IterationRpRayReconstruction implements AutoCloseable {
    private static final String[] STAGES = {"composite5", "composite25", "composite43", "composite50", "composite51", "composite53"};
    private static final int SPECULAR = 1 << 2, TRANSLUCENT = 1 << 3, DOF = 1 << 5;
    private static final int[] PLANES = {DlssInterop.COLOR, DlssInterop.DIFFUSE_ALBEDO, DlssInterop.SPECULAR_ALBEDO,
            DlssInterop.NORMAL_ROUGHNESS, DlssInterop.SPECULAR_HIT_DISTANCE, DlssInterop.DEPTH_OF_FIELD, DlssInterop.EXPOSURE};
    private static final int[] FORMATS = {GL_RGBA16F, GL_RGBA16F, GL_RGBA16F, GL_RGBA16F, GL_R32F, GL_R16F, GL_R32F};
    private static final int[] IMAGE_PROPERTIES = {GL_IMAGE_BINDING_NAME, GL_IMAGE_BINDING_LEVEL, GL_IMAGE_BINDING_LAYERED,
            GL_IMAGE_BINDING_LAYER, GL_IMAGE_BINDING_ACCESS, GL_IMAGE_BINDING_FORMAT};
    private static final float[] SKY_ALBEDO = {0.5f, 0.5f, 0.5f, 0};
    private static final float[] SKY_NORMAL = {0, 0, 1, 0};
    private static final float[] ZERO = {0, 0, 0, 0};
    private final Map<String, Uniform> uniforms = new HashMap<>();
    private final GlImage[] images = new GlImage[5];
    private final GlImage[] sceneImages = new GlImage[3];
    private final int[] originalTextures = new int[2], backups = new int[2];
    private final List<DlssIrisAccess.Pass> replayPasses = new ArrayList<>();
    private final List<DlssIrisAccess.Pass> framePasses = new ArrayList<>();
    private final List<SavedPlane> framePlanes = new ArrayList<>();
    private final GlImage exposure;
    private final int program;
    private final RenderTargets targets;
    private final DlssIrisAccess.Pass translucent;
    private final GlImage previousDepth;
    private boolean skippedSpatial, checkpoint, frameCheckpoint;
    private int written, width, height;

    private record Uniform(int program, int location, int stage) {}
    private record SavedPlane(int original, int backup, int width, int height) {}

    IterationRpRayReconstruction(NativeSkyPipelineAccess iris, DlssIrisAccess.Composites composites) {
        targets = iris.cmi$targets();
        GlImage pixelData = null;
        GlImage priorDepth = null;
        for (var image : iris.cmi$images()) {
            String name = image.getSamplerName();
            if ("pixelData2D".equals(name)) pixelData = image;
            if ("img_prevDepth2D".equals(image.getName())) priorDepth = image;
            if ("cmiRrOpaque".equals(name)) sceneImages[0] = image;
            if ("cmiRrSpecular".equals(name)) sceneImages[1] = image;
            if ("cmiRrScene".equals(name)) sceneImages[2] = image;
            for (int i = 0; i < images.length; i++) {
                if (("cmiRrTex" + (i + 18)).equals(name)) images[i] = image;
            }
        }
        for (var image : images) if (image == null) throw new IllegalStateException("Iris RR guide image missing");
        for (var image : sceneImages) if (image == null) throw new IllegalStateException("Iris RR radiance image missing");
        if (pixelData == null) throw new IllegalStateException("IterationRP exposure image missing");
        exposure = pixelData;
        previousDepth = priorDepth;
        DlssIrisAccess.Pass historyWriter = null;
        boolean afterTracing = false;
        for (Object object : composites.cmi$passes()) {
            var pass = (DlssIrisAccess.Pass) object;
            if ("composite65".equals(pass.cmi$name())) break;
            afterTracing |= "composite5".equals(pass.cmi$name());
            if (afterTracing) framePasses.add(pass);
            if (pass.cmi$program() == null) continue;
            if ("composite50".equals(pass.cmi$name())) historyWriter = pass;
            if (spatial(pass.cmi$name()) || "composite50".equals(pass.cmi$name())
                    || "composite51".equals(pass.cmi$name()) || "composite53".equals(pass.cmi$name())) {
                if (DlssRuntime.hasIrisCompute(pass) || pass.cmi$viewport().scale() != 1
                        || pass.cmi$viewport().viewportX() != 0 || pass.cmi$viewport().viewportY() != 0)
                    throw new IllegalStateException("Iris RR replay stage changed: " + pass.cmi$name());
                replayPasses.add(pass);
            }
            for (int i = 0; i < STAGES.length; i++) {
                if (!STAGES[i].equals(pass.cmi$name())) continue;
                int code = pass.cmi$program().getProgramId();
                int capture = glGetUniformLocation(code, IterationRpRtxContract.CAPTURE);
                if (capture >= 0) uniforms.put(STAGES[i], new Uniform(code, capture, i));
            }
        }
        for (int i = 0; i < STAGES.length - 1; i++)
            if (!uniforms.containsKey(STAGES[i])) throw new IllegalStateException("Missing linked RR program: " + STAGES[i]);
        translucent = historyWriter;
        program = GpuShaderCompiler.compute("IterationRP NGX guide transfer",
                GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/dlss/").apply("iterationrp_rr_inputs.comp"));
    }

    void begin(int width, int height, boolean nrdFallback) {
        written = 0;
        skippedSpatial = checkpoint = frameCheckpoint = false;
        if (this.width == 0) {
            this.width = width;
            this.height = height;
            for (int i = 0; i < images.length; i++) validateGrid(images[i].getId(), FORMATS[i + 1]);
            for (var image : sceneImages) validateGrid(image.getId(), GL_RGBA16F);
        }
        if (nrdFallback) saveFrame();
        if (!frameCheckpoint && backups[0] == 0) for (int i = 0; i < backups.length; i++) {
            int attachment = i == 0 ? 6 : 9;
            var target = targets.get(attachment);
            if (target == null) throw new IllegalStateException("IterationRP replay colortex" + attachment + " is unavailable");
            int source = translucent.cmi$flipped().contains(attachment) ? target.getAltTexture() : target.getMainTexture();
            validateGrid(source, GL_RGBA16F);
            originalTextures[i] = source;
            backups[i] = glCreateTextures(GL_TEXTURE_2D);
            glTextureStorage2D(backups[i], 1, GL_RGBA16F, width, height);
        }
        glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT);
        for (int i = 0; i < images.length; i++)
            glClearTexImage(images[i].getId(), 0, i < 3 ? GL_RGBA : GL_RED, GL_FLOAT,
                    i == 0 ? SKY_ALBEDO : i == 2 ? SKY_NORMAL : ZERO);
        for (var image : sceneImages) glClearTexImage(image.getId(), 0, GL_RGBA, GL_FLOAT, ZERO);
    }

    private void validateGrid(int texture, int format) {
        if (glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_WIDTH) != width
                || glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_HEIGHT) != height
                || glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_INTERNAL_FORMAT) != format)
            throw new IllegalStateException("IterationRP RR radiance and replay images must share the required raster and format");
    }

    void draw(String name, Runnable render) {
        Uniform capture = uniforms.get(name);
        if (capture == null) {
            render.run();
            return;
        }
        if (capture.stage == 3 && !frameCheckpoint) {
            beforeCopy();
            for (int i = 0; i < backups.length; i++) copy(originalTextures[i], backups[i]);
            afterCopy();
            checkpoint = true;
        } else if (capture.stage != 0) {
            glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_FRAMEBUFFER_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
        }
        glProgramUniform1i(capture.program, capture.location, 1);
        try {
            render.run();
            written |= 1 << capture.stage;
        } finally {
            glProgramUniform1i(capture.program, capture.location, 0);
        }
    }

    boolean stage(String name) { return uniforms.containsKey(name); }
    boolean dof() { return (written & DOF) != 0; }

    private static boolean spatial(String name) {
        return "composite46".equals(name) || "composite47".equals(name) || "composite48".equals(name);
    }

    boolean skip(String name) {
        if (!spatial(name) || (written & SPECULAR) == 0) return false;
        skippedSpatial = true;
        return true;
    }

    void recover(Consumer<DlssIrisAccess.Pass> replay) {
        boolean restoreScene = (written & TRANSLUCENT) != 0;
        if (frameCheckpoint) {
            beforeCopy();
            for (var plane : framePlanes) copy(plane.backup, plane.original, plane.width, plane.height);
            afterCopy();
            for (var pass : framePasses) replay.accept(pass);
        } else {
            if (restoreScene && checkpoint) {
                beforeCopy();
                for (int i = 0; i < backups.length; i++) copy(backups[i], originalTextures[i]);
                afterCopy();
            }
            for (var pass : replayPasses) {
                if (spatial(pass.cmi$name()) ? skippedSpatial : restoreScene) replay.accept(pass);
            }
        }
        frameCheckpoint = checkpoint = skippedSpatial = false;
        written = 0;
    }

    private void saveFrame() {
        if (framePlanes.isEmpty()) {
            for (int color : new int[]{0, 6, 8, 9, 10, 11, 12}) {
                var target = targets.get(color);
                if (target == null) throw new IllegalStateException("IterationRP replay colortex" + color + " is unavailable");
                attachPlane(target.getMainTexture());
                attachPlane(target.getAltTexture());
            }
            if (previousDepth != null) attachPlane(previousDepth.getId());
        }
        beforeCopy();
        for (var plane : framePlanes) copy(plane.original, plane.backup, plane.width, plane.height);
        afterCopy();
        frameCheckpoint = true;
    }

    private void attachPlane(int texture) {
        int w = glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_WIDTH);
        int h = glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_HEIGHT);
        int format = glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_INTERNAL_FORMAT);
        if (w == 0 || h == 0 || format == 0) throw new IllegalStateException("IterationRP replay attachment unavailable");
        int backup = glCreateTextures(GL_TEXTURE_2D);
        framePlanes.add(new SavedPlane(texture, backup, w, h));
        glTextureStorage2D(backup, 1, format, w, h);
    }

    private void copy(int source, int destination) {
        copy(source, destination, width, height);
    }

    private static void copy(int source, int destination, int width, int height) {
        glCopyImageSubData(source, GL_TEXTURE_2D, 0, 0, 0, 0, destination, GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
    }

    private static void beforeCopy() {
        glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_FRAMEBUFFER_BARRIER_BIT);
    }

    private static void afterCopy() {
        glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT);
    }

    void transfer(DlssInterop slot, int color, int width, int height) {
        if ((written & 31) != 31) throw new IllegalStateException("IterationRP did not produce the frame's RR scene and guides");
        int current = glGetInteger(GL_CURRENT_PROGRAM);
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        try (var stack = MemoryStack.stackPush()) {
            var state = stack.mallocInt(PLANES.length * 8);
            for (int unit = 0; unit < PLANES.length; unit++) {
                glActiveTexture(GL_TEXTURE0 + unit);
                state.put(glGetInteger(GL_TEXTURE_BINDING_2D)).put(glGetIntegeri(GL_SAMPLER_BINDING, unit));
                for (int property : IMAGE_PROPERTIES) state.put(glGetIntegeri(property, unit));
                int source = unit == 0 ? color : unit == 6 ? exposure.getId() : images[unit - 1].getId();
                glBindTexture(GL_TEXTURE_2D, source);
                glBindSampler(unit, 0);
                glBindImageTexture(unit, slot.textures[PLANES[unit]], 0, false, 0, GL_WRITE_ONLY, FORMATS[unit]);
            }
            try {
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_FRAMEBUFFER_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
                glUseProgram(program);
                glDispatchCompute((width + 15) / 16, (height + 7) / 8, 1);
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
            } finally {
                state.flip();
                for (int unit = 0; unit < PLANES.length; unit++) {
                    glActiveTexture(GL_TEXTURE0 + unit);
                    glBindTexture(GL_TEXTURE_2D, state.get());
                    glBindSampler(unit, state.get());
                    glBindImageTexture(unit, state.get(), state.get(), state.get() != 0, state.get(), state.get(), state.get());
                }
                glActiveTexture(active);
                glUseProgram(current);
            }
        }
    }

    @Override
    public void close() {
        GpuShaderCompiler.forget(program);
        glDeleteProgram(program);
        glDeleteTextures(backups);
        for (var plane : framePlanes) glDeleteTextures(plane.backup);
    }
}
