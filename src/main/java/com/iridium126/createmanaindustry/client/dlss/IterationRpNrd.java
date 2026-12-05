package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormGpuDevices;
import com.iridium126.createmanaindustry.client.render.shaderpack.IterationRpRtxContract;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;
import com.iridium126.createmanaindustry.client.xessfg.XessFgCoordinates;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime;
import com.iridium126.createmanaindustry.mixin.iris.DlssIrisAccess;
import com.iridium126.createmanaindustry.mixin.iris.NativeSkyPipelineAccess;
import java.io.IOException;
import java.util.Locale;
import net.irisshaders.iris.gl.image.GlImage;
import net.irisshaders.iris.targets.RenderTargets;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL45.*;

/** Keeps both NRD histories private. The pack's native output stays usable at every cut. */
public final class IterationRpNrd implements AutoCloseable {
    private static final String[] PRODUCERS = {"composite5", "composite43"};
    private static final String[] CONSUMERS = {"composite25", "composite50"};
    public static int nativeFilterSignal(String name) {
        return switch (name) {
            case "composite10", "composite11", "composite12", "composite13", "composite14",
                 "composite15", "composite16", "composite17", "composite18", "composite19" -> 0;
            case "composite44", "composite46", "composite47", "composite48" -> 1;
            default -> -1;
        };
    }
    private static final int[] REBLUR_ALGORITHMS = {3, 5};
    private final NativeSkyPipelineAccess iris;
    private final ShaderPackSession pack;
    private final Signal[] signals = new Signal[2];
    private final GlImage[] guides = new GlImage[5];
    private final int width, height, transfer, extentUniform, specularUniform, publishUniform, reblurUniform;
    private final Uniform[] captures = new Uniform[2], outputs = new Uniform[2];
    private final boolean[] unavailable = new boolean[2];
    private final long luid;
    private Uniform sigmaCapture, sigmaOutput;
    private GlImage sigmaInput, sigmaResult, rawSpecular;
    private int sigmaTransfer;
    private int sigmaExtentUniform, sigmaPublishUniform;
    private Signal sigma;
    private boolean sigmaUnavailable, sigmaAttempted;
    private DlssPass motion;
    private View current, previous;
    private boolean frameReady, reset, ownsMotion;

    private record View(Matrix4fc modelView, Matrix4fc projection, Vec3 position, XessFgCoordinates raster,
                        long time, int cameraMode) {
        Matrix4f into(View prior, boolean translated) {
            Matrix4f result = new Matrix4f(prior.projection).mul(prior.modelView);
            if (translated) {
                var delta = position.subtract(prior.position);
                result.translate((float) delta.x, (float) delta.y, (float) delta.z);
            }
            return result.mul(new Matrix4f(projection).mul(modelView).invert());
        }
    }

    private record Uniform(int program, int location) {
        void set(boolean enabled) { glProgramUniform1i(program, location, enabled ? 1 : 0); }
    }

    private static final class Signal implements AutoCloseable {
        final Uniform capture, output;
        final DlssInterop[] slots = new DlssInterop[DlssNative.SLOTS];
        final long nativeSession;
        final boolean reblur;
        long serial;
        double gpuMs = -1;
        boolean ready, attempted, reset = true, failed;

        Signal(Uniform capture, Uniform output, long luid, int width, int height, int algorithm) {
            this.capture = capture;
            this.output = output;
            reblur = algorithm == 3 || algorithm == 5;
            nativeSession = DlssNative.createNrd(luid, width, height, algorithm);
            try {
                for (int i = 0; i < slots.length; i++)
                    slots[i] = new DlssInterop(nativeSession, i, width, height, width, height, true, true);
            } catch (RuntimeException | LinkageError failure) {
                close();
                throw failure;
            }
        }

        @Override
        public void close() {
            for (var resource : slots) if (resource != null) resource.close();
            DlssNative.destroy(nativeSession);
        }
    }

    public IterationRpNrd(NativeSkyPipelineAccess iris, DlssIrisAccess.Composites composites,
                          ShaderPackSession pack, int width, int height) throws IOException {
        this.iris = iris;
        this.pack = pack;
        this.width = width;
        this.height = height;
        for (var image : iris.cmi$images()) {
            for (int i = 0; i < guides.length; i++)
                if (("cmiNrdTex" + (18 + i)).equals(image.getSamplerName())) guides[i] = image;
            if ("cmiRrSpecular".equals(image.getSamplerName())) rawSpecular = image;
            if ("cmiNrdSigmaIn".equals(image.getSamplerName())) sigmaInput = image;
            if ("cmiNrdSigmaOut".equals(image.getSamplerName())) sigmaResult = image;
        }
        for (var guide : guides)
            if (guide == null) throw new IllegalStateException("NRD planes were not loaded by Iris");
        var adapter = StormGpuDevices.renderAdapter();
        luid = adapter.luid();
        if (luid == 0 || adapter.nodes() != 1) throw new IllegalStateException("Iris OpenGL adapter has no single-node D3D12 LUID");
        DlssNative.load(Minecraft.getInstance().gameDirectory.toPath());
        transfer = GpuShaderCompiler.compute("IterationRP NRD signal transfer",
                GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/dlss/").apply("iterationrp_nrd_io.comp"));
        extentUniform = glGetUniformLocation(transfer, "extent");
        specularUniform = glGetUniformLocation(transfer, "specular");
        publishUniform = glGetUniformLocation(transfer, "publish");
        reblurUniform = glGetUniformLocation(transfer, "reblur");
        try {
            motion = new DlssPass();
            for (int i = 0; i < signals.length; i++) {
                captures[i] = find(composites, PRODUCERS[i], IterationRpRtxContract.NRD_CAPTURE, i == 0 ? 6 : 8);
                outputs[i] = find(composites, CONSUMERS[i], IterationRpRtxContract.NRD_OUTPUT, i == 0 ? 6 : 0);
                unavailable[i] = captures[i] == null || outputs[i] == null || i == 1 && rawSpecular == null;
            }
            if (sigmaInput != null && sigmaResult != null) {
                sigmaCapture = find(composites, "composite25", IterationRpRtxContract.SIGMA_CAPTURE, 6);
                sigmaOutput = find(composites, "composite25", IterationRpRtxContract.SIGMA_OUTPUT, 6);
                if (sigmaCapture != null && sigmaOutput != null) {
                    sigmaTransfer = GpuShaderCompiler.compute("IterationRP SIGMA transfer",
                            GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/dlss/").apply("iterationrp_sigma_io.comp"));
                    sigmaExtentUniform = glGetUniformLocation(sigmaTransfer, "extent");
                    sigmaPublishUniform = glGetUniformLocation(sigmaTransfer, "publish");
                }
            }
            if (sigmaTransfer == 0 && (captures[0] == null || unavailable[0]) && (captures[1] == null || unavailable[1]))
                throw new IllegalStateException("NRD producer and consumer programs are unavailable");
            if (sigmaTransfer == 0) pack.sigmaStatus("native shadow: effective composite25 has no SIGMA bindings");
            else pack.sigmaStatus("awaiting eligible opaque shadow receivers");
        } catch (RuntimeException | LinkageError failure) {
            close();
            throw failure;
        }
    }

    private static Uniform find(DlssIrisAccess.Composites composites, String stage, String name, int attachment) {
        for (Object entry : composites.cmi$passes()) {
            var pass = (DlssIrisAccess.Pass) entry;
            if (!stage.equals(pass.cmi$name()) || pass.cmi$program() == null) continue;
            var viewport = pass.cmi$viewport();
            var outputs = pass.cmi$drawBuffers();
            if (viewport.scale() != 1 || viewport.viewportX() != 0 || viewport.viewportY() != 0
                    || outputs.length != 1 || outputs[0] != attachment) return null;
            int program = pass.cmi$program().getProgramId(), location = glGetUniformLocation(program, name);
            return location < 0 ? null : new Uniform(program, location);
        }
        return null;
    }

    public boolean replaces(int signal) {
        return captures[signal] != null && !unavailable[signal];
    }

    public boolean hasSigma() { return sigmaTransfer != 0 && !sigmaUnavailable; }

    public boolean hasRadiance() {
        return replaces(0) || replaces(1);
    }

    public boolean matches(ShaderPackSession active, int w, int h) {
        return active == pack && width == w && height == h;
    }

    public void begin(XessFgCoordinates raster) {
        for (var s : signals) if (s != null) s.ready = s.attempted = false;
        sigmaAttempted = false;
        if (sigma != null) sigma.ready = false;
        frameReady = raster != null && raster.scaleX() == 1 && raster.scaleY() == 1
                && raster.warp() == XessFgCoordinates.Warp.NONE;
        current = null;
        var client = Minecraft.getInstance();
        if (frameReady && !DlssRuntime.irisActive()) {
            XessFgRuntime.beginDlssMotion(client.level, width, height);
            ownsMotion = true;
        }
    }

    public void pose(Camera camera, Matrix4fc view, Matrix4fc projection, XessFgCoordinates raster) {
        if (!frameReady || raster == null) return;
        current = new View(new Matrix4f(view), new Matrix4f(projection), camera.getPosition(), raster, System.nanoTime(),
                Minecraft.getInstance().options.getCameraType().ordinal());
        reset = previous == null || current.cameraMode != previous.cameraMode
                || current.time - previous.time > 250_000_000L
                || current.position.distanceToSqr(previous.position) > 64
                || view.m02() * previous.modelView.m02() + view.m12() * previous.modelView.m12()
                        + view.m22() * previous.modelView.m22() < 0.5f;
    }

    public void end() {
        if (ownsMotion) XessFgRuntime.finishDlssMotion(current != null && !RtxFrame.discarded());
        ownsMotion = false;
        for (int i = 0; i < signals.length; i++) {
            Signal signal = signals[i];
            if (signal == null) continue;
            if (signal.failed) {
                signal.close();
                signals[i] = null;
                unavailable[i] = true;
            } else if (!signal.ready) signal.reset = true;
        }
        if (sigma != null && !sigma.ready) sigma.reset = true;
        previous = RtxFrame.discarded() ? null : current;
        current = null;
        frameReady = false;
    }

    public boolean draw(DlssIrisAccess.Pass stage, Runnable draw) {
        if (current == null) {
            int signal = PRODUCERS[0].equals(stage.cmi$name()) ? 0 : PRODUCERS[1].equals(stage.cmi$name()) ? 1 : -1;
            if (signal < 0 || !replaces(signal)) return false;
            unavailable[signal] = true;
            failRadiance(signal != 0, new IllegalStateException("No camera pose for NRD"));
            return true;
        }
        for (int i = 0; i < signals.length; i++) {
            Signal signal = signals[i];
            if (PRODUCERS[i].equals(stage.cmi$name()) && signal == null && captures[i] != null && !unavailable[i]) {
                try {
                    int algorithm = REBLUR_ALGORITHMS[i];
                    signal = signals[i] = new Signal(captures[i], outputs[i], luid, width, height, algorithm);
                } catch (RuntimeException | LinkageError failure) {
                    unavailable[i] = true;
                    failRadiance(i != 0, failure);
                    return true;
                }
            }
            if (signal == null || signal.failed) continue;
            if (PRODUCERS[i].equals(stage.cmi$name())) return capture(signal, draw, i != 0);
            if (CONSUMERS[i].equals(stage.cmi$name()) && signal.ready) {
                signal.output.set(true);
                try { draw.run(); } finally { signal.output.set(false); }
                pack.nrdPublished();
                return true;
            }
        }
        return false;
    }

    /** The capture draw discards its ordinary scene output. Only the subsequent shaded draw may publish. */
    public void drawSigma(DlssIrisAccess.Pass stage, Runnable capture, Runnable shaded) {
        if (sigmaTransfer == 0 || sigmaUnavailable || !"composite25".equals(stage.cmi$name())) {
            shaded.run();
            return;
        }
        if (!sigmaAttempted) {
            sigmaAttempted = true;
            try (var timing = ParticleFrameStages.begin("iterationrp.nrd.sigma")) {
                if (current == null) throw new IllegalStateException("No camera pose for SIGMA");
                if (sigma == null) sigma = new Signal(sigmaCapture, sigmaOutput, luid, width, height, 2);
                int index = (int) (sigma.serial % sigma.slots.length);
                if (DlssNative.available(sigma.nativeSession, index)) {
                    glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT);
                    glClearTexImage(sigmaInput.getId(), 0, GL_RGBA, GL_FLOAT, (java.nio.ByteBuffer) null);
                    sigma.capture.set(true);
                    try { capture.run(); } finally { sigma.capture.set(false); }
                    evaluateSigma(sigma, index);
                    sigma.ready = true;
                    pack.sigmaStatus("SIGMA output available for opaque shadow receivers" + elapsed("shadow", sigma));
                } else throw new IllegalStateException("No available SIGMA slot");
            } catch (RuntimeException | LinkageError failure) {
                sigmaUnavailable = true;
                if (sigma != null) {
                    sigma.close();
                    sigma = null;
                }
                pack.sigmaStatus("frame discarded; native next: " + failure.getMessage());
                RtxFrame.fail("SIGMA", width, height, "native opaque shadow filtering", failure);
                return;
            }
        }
        if (sigma == null || !sigma.ready) {
            shaded.run();
            return;
        }
        sigma.output.set(true);
        pack.sigmaPublished();
        try { shaded.run(); } finally { sigma.output.set(false); }
    }

    private void evaluateSigma(Signal signal, int index) {
        var slot = signal.slots[index];
        boolean historyReset = reset || signal.reset;
        var solid = com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.INSTANCE.irisSolid();
        int depth = solid == null ? iris.cmi$targets().getDepthTextureNoTranslucents().getTextureId() : solid.texture();
        var raster = current.raster;
        View prior = historyReset ? current : previous;
        boolean profile = ParticleFrameStages.active();
        signal.gpuMs = profile && signal.serial >= signal.slots.length ? DlssNative.pollGpuTime(signal.nativeSession, index) : -1;
        XessFgRuntime.dlssWorldMotion(historyReset, depth, width, height, raster, (opaque, winners, translucent) ->
                motion.world(slot, width, height, depth, raster.jitterX(), raster.jitterY(), current.into(prior, true),
                        current.into(prior, false), raster, prior.raster, opaque, 0, 0));
        transferSigma(slot, false);
        long token = ++signal.serial + 1;
        slot.publish(token);
        DlssNative.evaluateNrd(signal.nativeSession, index, token, raster.jitterX(), -raster.jitterY(),
                elapsedMs(prior, historyReset), historyReset, profile, matrices(prior));
        slot.acquire(token);
        transferSigma(slot, true);
        signal.reset = false;
    }

    private void transferSigma(DlssInterop slot, boolean publish) {
        int program = glGetInteger(GL_CURRENT_PROGRAM), active = glGetInteger(GL_ACTIVE_TEXTURE);
        int first = publish ? 2 : 0, last = publish ? 3 : 2;
        glActiveTexture(GL_TEXTURE0);
        int texture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetIntegeri(GL_SAMPLER_BINDING, 0);
        try (var stack = MemoryStack.stackPush()) {
            var images = stack.mallocInt((last - first) * 6);
            for (int i = first; i < last; i++) {
                images.put(glGetIntegeri(GL_IMAGE_BINDING_NAME, i)).put(glGetIntegeri(GL_IMAGE_BINDING_LEVEL, i))
                        .put(glGetIntegeri(GL_IMAGE_BINDING_LAYERED, i)).put(glGetIntegeri(GL_IMAGE_BINDING_LAYER, i))
                        .put(glGetIntegeri(GL_IMAGE_BINDING_ACCESS, i)).put(glGetIntegeri(GL_IMAGE_BINDING_FORMAT, i));
            }
            try {
                glBindTexture(GL_TEXTURE_2D, publish ? slot.textures[DlssInterop.DEPTH_OF_FIELD] : sigmaInput.getId());
                glBindSampler(0, 0);
                if (publish) glBindImageTexture(2, sigmaResult.getId(), 0, false, 0, GL_WRITE_ONLY, GL_R16F);
                else {
                    glBindImageTexture(0, slot.textures[DlssInterop.DEPTH], 0, false, 0, GL_WRITE_ONLY, GL_R32F);
                    glBindImageTexture(1, slot.textures[DlssInterop.SPECULAR_HIT_DISTANCE], 0, false, 0, GL_WRITE_ONLY, GL_R32F);
                }
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
                glProgramUniform2i(sigmaTransfer, sigmaExtentUniform, width, height);
                glProgramUniform1i(sigmaTransfer, sigmaPublishUniform, publish ? 1 : 0);
                glUseProgram(sigmaTransfer);
                glDispatchCompute((width + 15) / 16, (height + 7) / 8, 1);
                glMemoryBarrier(GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);
            } finally {
                images.flip();
                for (int i = first; i < last; i++)
                    glBindImageTexture(i, images.get(), images.get(), images.get() != 0, images.get(), images.get(), images.get());
                glBindTexture(GL_TEXTURE_2D, texture);
                glBindSampler(0, sampler);
                glActiveTexture(active);
                glUseProgram(program);
            }
        }
    }

    private boolean capture(Signal signal, Runnable draw, boolean specular) {
        if (signal.attempted) return false;
        signal.attempted = true;
        int index = (int) (signal.serial % signal.slots.length);
        try {
            if (!DlssNative.available(signal.nativeSession, index))
                throw new IllegalStateException("No available NRD slot");
            glMemoryBarrier(GL_TEXTURE_UPDATE_BARRIER_BIT);
            glClearTexImage(guides[0].getId(), 0, GL_RGBA, GL_FLOAT, (java.nio.ByteBuffer) null);
            glClearTexImage(guides[3].getId(), 0, GL_RED, GL_FLOAT, (java.nio.ByteBuffer) null);
            if (specular) glClearTexImage(rawSpecular.getId(), 0, GL_RGBA, GL_FLOAT, (java.nio.ByteBuffer) null);
        } catch (RuntimeException | LinkageError failure) {
            reject(signal, failure, specular);
            return true;
        }
        signal.capture.set(true);
        try { draw.run(); } finally { signal.capture.set(false); }
        try (var timing = ParticleFrameStages.begin(specular ? "iterationrp.nrd.specular" : "iterationrp.nrd.diffuse")) {
            evaluate(signal, index, specular);
            signal.ready = true;
            pack.nrdStatus((signal.reblur ? "REBLUR" : "RELAX") + " published " + (specular ? "specular" : "diffuse")
                    + " RGB" + elapsed("diffuse", signals[0]) + elapsed("specular", signals[1]));
        } catch (RuntimeException | LinkageError failure) {
            reject(signal, failure, specular);
        }
        return true;
    }

    private static String elapsed(String name, Signal signal) {
        return signal == null || signal.gpuMs < 0 ? "" : String.format(Locale.ROOT, "; %s GPU %.3f ms", name, signal.gpuMs);
    }

    private void reject(Signal signal, Throwable failure, boolean specular) {
        signal.failed = true;
        failRadiance(specular, failure);
    }

    private void failRadiance(boolean specular, Throwable failure) {
        String signal = specular ? "specular" : "diffuse";
        pack.nrdStatus("frame discarded; native next (" + signal + "): " + failure.getMessage());
        RtxFrame.fail("NRD " + signal, width, height, "native " + signal + " filtering", failure);
    }

    private void evaluate(Signal signal, int index, boolean specular) {
        boolean historyReset = reset || signal.reset;
        View prior = historyReset ? current : previous;
        DlssInterop slot = signal.slots[index];
        boolean profile = ParticleFrameStages.active();
        signal.gpuMs = profile && signal.serial >= signal.slots.length ? DlssNative.pollGpuTime(signal.nativeSession, index) : -1;
        RenderTargets targets = iris.cmi$targets();
        var inputs = com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.INSTANCE;
        var scene = specular ? inputs.irisComplete() : inputs.irisSolid();
        int depth = scene != null ? scene.texture()
                : specular ? targets.getDepthTexture() : targets.getDepthTextureNoTranslucents().getTextureId();
        var raster = current.raster;
        XessFgRuntime.dlssWorldMotion(historyReset, depth, width, height, raster, (opaque, winners, translucent) ->
                motion.world(slot, width, height, depth, raster.jitterX(), raster.jitterY(),
                        current.into(prior, true), current.into(prior, false), raster, prior.raster,
                        opaque, specular ? winners : 0, specular ? translucent : 0));
        transfer(slot, specular, signal.reblur, false);
        long token = ++signal.serial + 1; // The interop bootstrap fence owns value 1.
        slot.publish(token);
        DlssNative.evaluateNrd(signal.nativeSession, index, token, raster.jitterX(), -raster.jitterY(),
                elapsedMs(prior, historyReset), historyReset, profile, matrices(prior));
        slot.acquire(token);
        transfer(slot, specular, signal.reblur, true);
        signal.reset = false;
    }

    private float elapsedMs(View prior, boolean historyReset) {
        return historyReset ? 16.67f : Math.max(0.1f, (current.time - prior.time) / 1_000_000f);
    }

    private float[] matrices(View prior) {
        float[] matrices = new float[64];
        current.modelView.get(matrices, 0);
        d3dProjection(current.projection).get(matrices, 16);
        var delta = current.position.subtract(prior.position);
        new Matrix4f(prior.modelView).translate((float) delta.x, (float) delta.y, (float) delta.z).get(matrices, 32);
        d3dProjection(prior.projection).get(matrices, 48);
        return matrices;
    }

    private static Matrix4f d3dProjection(Matrix4fc glProjection) {
        return new Matrix4f().m22(0.5f).m32(0.5f).mul(glProjection);
    }

    private void transfer(DlssInterop slot, boolean specular, boolean reblur, boolean publish) {
        int program = glGetInteger(GL_CURRENT_PROGRAM), active = glGetInteger(GL_ACTIVE_TEXTURE);
        int[] inputs = {guides[0].getId(), guides[2].getId(), guides[3].getId(),
                publish ? slot.textures[DlssInterop.OUTPUT] : 0, publish && specular ? guides[4].getId() : 0};
        int[] outputs = {slot.textures[DlssInterop.COLOR], slot.textures[DlssInterop.NORMAL_ROUGHNESS],
                slot.textures[DlssInterop.DEPTH], guides[1].getId()};
        int[] formats = {GL_RGBA16F, GL_RGB10_A2, GL_R32F, GL_RGBA16F};
        int first = publish ? 3 : 0, last = publish ? 4 : 3;
        try (var stack = MemoryStack.stackPush()) {
            var textures = stack.mallocInt(inputs.length * 2);
            var images = stack.mallocInt((last - first) * 6);
            for (int i = 0; i < inputs.length; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                textures.put(glGetInteger(GL_TEXTURE_BINDING_2D)).put(glGetIntegeri(GL_SAMPLER_BINDING, i));
                glBindTexture(GL_TEXTURE_2D, inputs[i]);
                glBindSampler(i, 0);
            }
            for (int i = first; i < last; i++) {
                images.put(glGetIntegeri(GL_IMAGE_BINDING_NAME, i)).put(glGetIntegeri(GL_IMAGE_BINDING_LEVEL, i))
                        .put(glGetIntegeri(GL_IMAGE_BINDING_LAYERED, i)).put(glGetIntegeri(GL_IMAGE_BINDING_LAYER, i))
                        .put(glGetIntegeri(GL_IMAGE_BINDING_ACCESS, i)).put(glGetIntegeri(GL_IMAGE_BINDING_FORMAT, i));
                glBindImageTexture(i, outputs[i], 0, false, 0, GL_WRITE_ONLY, formats[i]);
            }
            try {
                glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                glProgramUniform2i(transfer, extentUniform, width, height);
                glProgramUniform1i(transfer, reblurUniform, reblur ? 1 : 0);
                glProgramUniform1i(transfer, specularUniform, specular ? 1 : 0);
                glProgramUniform1i(transfer, publishUniform, publish ? 1 : 0);
                glUseProgram(transfer);
                glDispatchCompute((width + 15) / 16, (height + 7) / 8, 1);
                glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
            } finally {
                images.flip();
                for (int i = first; i < last; i++)
                    glBindImageTexture(i, images.get(), images.get(), images.get() != 0, images.get(), images.get(), images.get());
                textures.flip();
                for (int i = 0; i < inputs.length; i++) {
                    glActiveTexture(GL_TEXTURE0 + i);
                    glBindTexture(GL_TEXTURE_2D, textures.get());
                    glBindSampler(i, textures.get());
                }
                glActiveTexture(active);
                glUseProgram(program);
            }
        }
    }

    @Override
    public void close() {
        end();
        for (var signal : signals) if (signal != null) signal.close();
        if (sigma != null) sigma.close();
        if (motion != null) motion.close();
        GpuShaderCompiler.forget(transfer);
        glDeleteProgram(transfer);
        if (sigmaTransfer != 0) {
            GpuShaderCompiler.forget(sigmaTransfer);
            glDeleteProgram(sigmaTransfer);
        }
    }
}
