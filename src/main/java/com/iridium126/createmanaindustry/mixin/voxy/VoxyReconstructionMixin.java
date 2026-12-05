package com.iridium126.createmanaindustry.mixin.voxy;

import com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import me.cortex.voxy.client.iris.IrisVoxyRenderPipelineData;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import com.iridium126.createmanaindustry.client.render.scene.VoxyJitter;
import com.iridium126.createmanaindustry.client.dlss.DlssRuntime;
import com.iridium126.createmanaindustry.client.dimension.lod.voxy.AllvrVoxyClientIngest;
import com.iridium126.createmanaindustry.client.dimension.render.sodium.AllvrSodiumBridge;
import me.cortex.voxy.client.core.IrisVoxyRenderPipeline;
import me.cortex.voxy.client.core.rendering.Viewport;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = IrisVoxyRenderPipeline.class, remap = false)
abstract class VoxyReconstructionMixin {
    @Shadow @Final private IrisVoxyRenderPipelineData data;
    @Unique private VoxyJitter cmi$jitter;
    @Unique private boolean cmi$jitterFailed;

    @Inject(method = "free", at = @At("HEAD"))
    private void cmi$free(CallbackInfo info) {
        if (cmi$jitter != null) cmi$jitter.close();
    }

    @Inject(method = "finish", at = @At("RETURN"))
    private void cmi$reconstructionDepth(Viewport<?> viewport, int source, int width, int height, CallbackInfo ci) {
        var inputs = WorldFrameInputs.INSTANCE;
        var family = ShaderPackSession.current().xessFgPack();
        boolean temporal = family != null && family != XessFgPack.BLISS && family != XessFgPack.ITERATION;
        if (!inputs.needsFar(temporal)) return;
        var pipeline = (IrisVoxyRenderPipeline) (Object) this;
        if (pipeline.fb.getDepthTex() == null || pipeline.fbTranslucent.getDepthTex() == null) return;
        var level = Minecraft.getInstance().level;
        int jitter = 0;
        if (temporal && pipeline.hasTAA() && !cmi$jitterFailed
                && (DlssRuntime.irisActive() || com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.acceptsVoxyDepth())) {
            try {
                if (cmi$jitter == null) cmi$jitter = new VoxyJitter(pipeline.taaFunction(0, "cmiVoxyOffset"));
                jitter = cmi$jitter.capture(() -> pipeline.bindUniforms(0));
            } catch (RuntimeException | LinkageError failure) {
                cmi$jitterFailed = true;
                com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.warn("Voxy raster jitter capture failed", failure);
            }
        }
        var projection = DlssRuntime.stableProjection(viewport.projection);
        var external = DlssRuntime.coordinates();
        float extraX = DlssRuntime.externalJitter() ? 2 * external.jitterX() / width : 0;
        float extraY = DlssRuntime.externalJitter() ? 2 * external.jitterY() / height : 0;
        inputs.far(pipeline.fb.getDepthTex().id, pipeline.fbTranslucent.getDepthTex().id,
                viewport.width, viewport.height, projection, viewport.modelView,
                new Vec3(viewport.cameraX, viewport.cameraY, viewport.cameraZ), pipeline.properties.isReverseZ(),
                pipeline.properties.isZero2One(), AllvrVoxyClientIngest.activeSlabId(level),
                AllvrSodiumBridge.window().epoch(), temporal, data.renderToVanillaDepth
                        && width == viewport.width && height == viewport.height, jitter, extraX, extraY, pipeline);
    }
}
