package com.iridium126.createmanaindustry.mixin.iris;

import com.google.common.collect.ImmutableList;
import com.iridium126.createmanaindustry.client.dlss.DlssRuntime;
import com.iridium126.createmanaindustry.client.dlss.RtxFrame;
import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.dlss.IterationRpNrd;
import com.iridium126.createmanaindustry.client.dlss.IterationRpPipelineAccess;
import com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame;
import com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects;
import com.iridium126.createmanaindustry.client.render.shaderpack.PackCapabilities;
import com.iridium126.createmanaindustry.client.render.shaderpack.IterationRpRtxContract;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.gl.program.ComputeProgram;
import net.irisshaders.iris.pipeline.CompositePass;
import net.irisshaders.iris.pipeline.CompositeRenderer;
import net.irisshaders.iris.pathways.FullScreenQuadRenderer;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = CompositeRenderer.class, remap = false)
abstract class DlssIrisCompositeMixin {
    @Shadow @Final private CompositePass compositePass;
    @Shadow @Final private RenderTargets renderTargets;
    @Shadow @Final private CustomUniforms customUniforms;
    @Unique private DlssIrisAccess.Pass cmi$postPass;
    @Unique private DlssIrisAccess.Pass cmi$compositeStage;
    @Unique private boolean cmi$worldEffectPass;
    @Unique private boolean cmi$resetRrHistory;
    @Unique private final java.util.Map<ComputeProgram, Boolean> cmi$nativeTracing = new java.util.IdentityHashMap<>();

    @WrapOperation(method = "renderAll", at = @At(value = "INVOKE",
            target = "Lcom/google/common/collect/ImmutableList;get(I)Ljava/lang/Object;"))
    private Object cmi$reconstructionCut(ImmutableList<?> passes, int index, Operation<Object> original) {
        Object pass = original.call(passes, index);
        if (compositePass == CompositePass.COMPOSITE) {
            var session = ShaderPackSession.current();
            boolean resolved = !RtxFrame.discarded() && DlssRuntime.irisPass(pass, renderTargets);
            if (resolved) customUniforms.update();
            cmi$postPass = DlssRuntime.irisPost() ? (DlssIrisAccess.Pass) pass : null;
            var stage=(DlssIrisAccess.Pass)pass;
            cmi$compositeStage = stage;
            cmi$resetRrHistory = "composite65".equals(stage.cmi$name()) && session.iterationRpRtxContract()
                    && !RiftRenderFrame.auxiliary() && !RtxFrame.discarded()
                    && session.finishIterationRpResolve(resolved && DlssRuntime.irisRrReconstructed(), resolved);
            cmi$worldEffectPass="composite51".equals(stage.cmi$name())
                    && ShaderPackSession.current().capabilities().worldPath()==PackCapabilities.WorldPath.LINEAR_BLEND
                    && stage.cmi$drawBuffers().length==1 && stage.cmi$drawBuffers()[0]==ShaderPackSession.current().capabilities().sceneBuffer()
                    && !RiftRenderFrame.auxiliary();
        }
        return pass;
    }

    @WrapOperation(method = "renderAll", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pathways/FullScreenQuadRenderer;renderQuad()V"))
    private void cmi$afterComposite(FullScreenQuadRenderer renderer, Operation<Void> original) {
        if (RtxFrame.discarded() || DlssRuntime.copyIrisHistory(cmi$postPass)) return;
        var stage = cmi$compositeStage;
        var pack = ShaderPackSession.current();
        boolean mainPack = stage != null && pack.iterationRpRtxContract() && !RiftRenderFrame.auxiliary();
        if (mainPack && "composite45".equals(stage.cmi$name()) && pack.skipEmptyReflectionPass()) return;
        if (mainPack) {
            int signal = IterationRpNrd.nativeFilterSignal(stage.cmi$name());
            if (signal >= 0 && (pack.rrFrame() || pack.nrdFrame(signal))) {
                pack.nativeFilterSkipped(signal);
                return;
            }
            if ("composite10".equals(stage.cmi$name()) || "composite44".equals(stage.cmi$name())) {
                if (pack.takeNativeFilterReset(signal)) {
                    cmi$drawWithHistoryReset(stage, () -> original.call(renderer));
                    return;
                }
            }
        }
        if (mainPack && (cmi$resetRrHistory || ParticleFrameStages.active() || cmi$usesRtx(stage.cmi$name(), pack)))
            cmi$drawIterationRp(stage, () -> original.call(renderer));
        else original.call(renderer);
        if (cmi$worldEffectPass && !RtxFrame.discarded()) {
            var depth = com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.INSTANCE.irisComplete();
            if (depth != null) IrisWorldEffects.renderLinearComposite(depth.texture());
        }
    }

    @Unique
    private static void cmi$drawWithHistoryReset(DlssIrisAccess.Pass stage, Runnable draw) {
        int program = stage.cmi$program().getProgramId();
        int reset = org.lwjgl.opengl.GL45.glGetUniformLocation(program, IterationRpRtxContract.RESET_NATIVE_FILTER);
        if (reset >= 0) org.lwjgl.opengl.GL45.glProgramUniform1i(program, reset, 1);
        try {
            draw.run();
        } finally {
            if (reset >= 0) org.lwjgl.opengl.GL45.glProgramUniform1i(program, reset, 0);
        }
    }

    @Unique
    private static boolean cmi$usesRtx(String name, ShaderPackSession pack) {
        if (DlssRuntime.capturesIrisRrStage(name)) return true;
        return switch (name) {
            case "composite5", "composite50" -> pack.dxrFrame() || pack.nrdFrame();
            case "composite25" -> pack.dxrFrame() || pack.nrdFrame() || pack.sigmaFrame();
            case "composite42" -> pack.dxrFrame();
            case "composite43" -> pack.nrdFrame();
            default -> false;
        };
    }

    @Unique
    private void cmi$drawIterationRp(DlssIrisAccess.Pass stage, Runnable draw) {
        String name = stage.cmi$name();
        int resetHistory = -1;
        int program = 0;
        if (cmi$resetRrHistory && stage.cmi$program() != null) {
            program = stage.cmi$program().getProgramId();
            resetHistory = org.lwjgl.opengl.GL45.glGetUniformLocation(program, DlssPack.RESET_ITERATION_RP_HISTORY);
            if (resetHistory >= 0) org.lwjgl.opengl.GL45.glProgramUniform1i(program, resetHistory, 1);
        }
        try (var timing = ParticleFrameStages.active() ? ParticleFrameStages.begin(cmi$timingName(name)) : null) {
            var pipeline = net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();
            var access = pipeline instanceof IterationRpPipelineAccess bridge ? bridge : null;
            var trace = access == null ? null : access.cmi$trace();
            if (trace == null) cmi$drawDenoisers(stage, draw, access);
            else trace.draw(stage, () -> cmi$drawDenoisers(stage, draw, access));
        } finally {
            if (resetHistory >= 0) org.lwjgl.opengl.GL45.glProgramUniform1i(program, resetHistory, 0);
        }
    }

    @Unique
    private static void cmi$drawDenoisers(DlssIrisAccess.Pass stage, Runnable draw, IterationRpPipelineAccess access) {
        String name = stage.cmi$name();
        IterationRpNrd nrd = access == null ? null : access.cmi$nrd();
        if (nrd == null) {
            if (!DlssRuntime.captureRrDraw(name, draw)) draw.run();
        } else {
            nrd.drawSigma(stage, draw, () -> {
                if (!DlssRuntime.captureRrDraw(name, draw)
                        && (DlssRuntime.irisRrSelected() || !nrd.draw(stage, draw))) draw.run();
            });
        }
    }

    @Unique
    private static String cmi$timingName(String name) {
        var features = ClientConfig.iterationRpRtx();
        if (features.dxr() && ("composite5".equals(name) || "composite42".equals(name) || "composite43".equals(name)))
            return "iterationrp.iris.trace." + name;
        if (features.nrd() && name.matches("composite(?:1[0-9]|4[46-8])"))
            return "iterationrp.iris.denoise." + name;
        return "iterationrp.iris." + name;
    }

    @WrapOperation(method = "renderAll", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;viewport(IIII)V"))
    private void cmi$postViewport(int x, int y, int width, int height, Operation<Void> original) {
        var pass = cmi$postPass;
        if (pass == null || !DlssRuntime.irisPost() || pass.cmi$drawBuffers().length == 0) {
            original.call(x, y, width, height);
            return;
        }
        var size = DlssRuntime.irisPostSize(pass.cmi$drawBuffers()[0]);
        var viewport = pass.cmi$viewport();
        original.call((int) (size.x * viewport.viewportX()), (int) (size.y * viewport.viewportY()),
                (int) (size.x * viewport.scale()), (int) (size.y * viewport.scale()));
    }

    @WrapOperation(method = "renderAll", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/gl/program/ComputeProgram;dispatch(FF)V"))
    private void cmi$postCompute(ComputeProgram compute, float width, float height, Operation<Void> original) {
        if (RtxFrame.discarded()) return;
        if (compositePass == CompositePass.COMPOSITE && ShaderPackSession.current().dxrSources()
                && !RiftRenderFrame.auxiliary()) {
            Object pipeline = net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();
            if (pipeline instanceof IterationRpPipelineAccess bridge && bridge.cmi$trace() != null
                    && ShaderPackSession.current().dxrFrame() && cmi$nativeTracing.computeIfAbsent(compute,
                    program -> org.lwjgl.opengl.GL45.glGetUniformLocation(program.getProgramId(), "cmi_SkipNativeTracing") >= 0)) return;
        }
        if (DlssRuntime.irisPost()) {
            original.call(compute, (float) DlssRuntime.irisPostWidth((int) width), (float) DlssRuntime.irisPostHeight((int) height));
        } else original.call(compute, width, height);
    }
}
