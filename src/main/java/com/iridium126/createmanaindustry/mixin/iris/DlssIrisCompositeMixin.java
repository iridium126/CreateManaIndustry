package com.iridium126.createmanaindustry.mixin.iris;

import com.google.common.collect.ImmutableList;
import com.iridium126.createmanaindustry.client.dlss.DlssRuntime;
import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.dlss.IterationRpNrd;
import com.iridium126.createmanaindustry.client.dlss.IterationRpPipelineAccess;
import com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame;
import com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects;
import com.iridium126.createmanaindustry.client.render.shaderpack.PackCapabilities;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.gl.program.ComputeProgram;
import net.irisshaders.iris.gl.program.Program;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.IrisRenderSystem;
import com.mojang.blaze3d.systems.RenderSystem;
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
    @Unique private java.util.function.Consumer<DlssIrisAccess.Pass> cmi$rrReplay;

    @WrapOperation(method = "renderAll", at = @At(value = "INVOKE",
            target = "Lcom/google/common/collect/ImmutableList;get(I)Ljava/lang/Object;"))
    private Object cmi$reconstructionCut(ImmutableList<?> passes, int index, Operation<Object> original) {
        Object pass = original.call(passes, index);
        if (compositePass == CompositePass.COMPOSITE) {
            var session = ShaderPackSession.current();
            if (session.rrSources() && cmi$rrReplay == null) cmi$rrReplay = this::cmi$replay;
            boolean resolved = cmi$rrReplay == null ? DlssRuntime.irisPass(pass, renderTargets)
                    : DlssRuntime.irisPass(pass, renderTargets, cmi$rrReplay);
            if (resolved) customUniforms.update();
            cmi$postPass = DlssRuntime.irisPost() ? (DlssIrisAccess.Pass) pass : null;
            var stage=(DlssIrisAccess.Pass)pass;
            cmi$compositeStage = stage;
            cmi$resetRrHistory = "composite65".equals(stage.cmi$name()) && session.iterationRpRtxContract()
                    && !RiftRenderFrame.auxiliary()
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
        if (DlssRuntime.copyIrisHistory(cmi$postPass)) return;
        var stage = cmi$compositeStage;
        var pack = ShaderPackSession.current();
        boolean mainPack = stage != null && pack.iterationRpRtxContract() && !RiftRenderFrame.auxiliary();
        if (mainPack && "composite45".equals(stage.cmi$name()) && pack.skipEmptyReflectionPass()) return;
        if (mainPack && DlssRuntime.skipRrSpatialPass(stage.cmi$name())) return;
        if (mainPack && (cmi$resetRrHistory || ParticleFrameStages.active() || cmi$usesRtx(stage.cmi$name(), pack)))
            cmi$drawIterationRp(stage, () -> original.call(renderer));
        else original.call(renderer);
        if (cmi$worldEffectPass)
            IrisWorldEffects.renderLinearComposite(renderTargets.getDepthTexture());
    }

    @Unique
    private static boolean cmi$usesRtx(String name, ShaderPackSession pack) {
        if (DlssRuntime.capturesIrisRrStage(name)) return true;
        if (!pack.rtxOwnsRaster()) return false;
        var features = ClientConfig.iterationRpRtx();
        return switch (name) {
            case "composite5" -> pack.dxrSources() && features.dxr() || pack.nrdSources() && features.nrd();
            case "composite42" -> pack.dxrSources() && features.dxr();
            case "composite25", "composite43", "composite50" -> pack.nrdSources() && features.nrd();
            default -> false;
        };
    }

    /** Reuse Iris' live programs and framebuffers to restore the original branches before its cut. */
    @Unique
    private void cmi$replay(DlssIrisAccess.Pass pass) {
        try (var timing = ParticleFrameStages.active() ? ParticleFrameStages.begin("iterationrp.rr.replay." + pass.cmi$name()) : null) {
            boolean dispatched = false;
            var targetSize = net.minecraft.client.Minecraft.getInstance().getMainRenderTarget();
            if (pass.cmi$compute() != null) for (var compute : pass.cmi$compute()) {
                if (compute == null) continue;
                compute.use();
                customUniforms.push(compute);
                compute.dispatch(targetSize.width, targetSize.height);
                dispatched = true;
            }
            if (dispatched) org.lwjgl.opengl.GL45.glMemoryBarrier(org.lwjgl.opengl.GL45.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                    | org.lwjgl.opengl.GL45.GL_TEXTURE_FETCH_BARRIER_BIT | org.lwjgl.opengl.GL45.GL_SHADER_STORAGE_BARRIER_BIT);
            Program.unbind();
            if (pass.cmi$program() == null) return;
            var viewport = pass.cmi$viewport();
            for (int index : pass.cmi$mipmapped()) {
                var target = renderTargets.get(index);
                if (target == null) continue;
                int texture = pass.cmi$flipped().contains(index) ? target.getAltTexture() : target.getMainTexture();
                IrisRenderSystem.generateMipmaps(texture, org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                IrisRenderSystem.texParameteri(texture, org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER,
                        target.getInternalFormat().getPixelFormat().isInteger() ? org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST
                                : org.lwjgl.opengl.GL11.GL_LINEAR_MIPMAP_LINEAR);
            }
            RenderSystem.viewport((int) (pass.cmi$viewWidth() * viewport.viewportX()), (int) (pass.cmi$viewHeight() * viewport.viewportY()),
                    (int) (pass.cmi$viewWidth() * viewport.scale()), (int) (pass.cmi$viewHeight() * viewport.scale()));
            pass.cmi$framebuffer().bind();
            pass.cmi$program().use();
            if (pass.cmi$blend() == null) RenderSystem.disableBlend(); else pass.cmi$blend().apply();
            customUniforms.push(pass.cmi$program());
            try {
                Object pipeline = net.irisshaders.iris.Iris.getPipelineManager().getPipelineNullable();
                var nrd = pipeline instanceof IterationRpPipelineAccess access ? access.cmi$nrd() : null;
                if (nrd == null) FullScreenQuadRenderer.INSTANCE.renderQuad();
                else {
                    Runnable draw = FullScreenQuadRenderer.INSTANCE::renderQuad;
                    nrd.drawSigma(pass, draw, () -> { if (!nrd.draw(pass, draw)) draw.run(); });
                }
                if ("composite51".equals(pass.cmi$name())) IrisWorldEffects.replayLinearComposite(renderTargets.getDepthTexture());
            } finally {
                BlendModeOverride.restore();
            }
            org.lwjgl.opengl.GL45.glMemoryBarrier(org.lwjgl.opengl.GL45.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT
                    | org.lwjgl.opengl.GL45.GL_TEXTURE_FETCH_BARRIER_BIT | org.lwjgl.opengl.GL45.GL_FRAMEBUFFER_BARRIER_BIT);
        }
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
            else trace.draw(stage, draw, () -> cmi$drawDenoisers(stage, draw, access));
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
                        && (DlssRuntime.irisRrCaptureActive() || !nrd.draw(stage, draw))) draw.run();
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
        if (DlssRuntime.irisPost()) {
            original.call(compute, (float) DlssRuntime.irisPostWidth((int) width), (float) DlssRuntime.irisPostHeight((int) height));
        } else original.call(compute, width, height);
    }
}
