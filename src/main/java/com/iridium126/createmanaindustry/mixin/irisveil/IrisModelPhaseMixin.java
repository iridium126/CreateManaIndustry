package com.iridium126.createmanaindustry.mixin.irisveil;

import com.iridium126.createmanaindustry.client.particles.shaderpack.CMIPackEntityMergeHook;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = IrisRenderingPipeline.class, remap = false)
abstract class IrisModelPhaseMixin {
    // Block entity buffers have been submitted. Iris still targets the opaque
    // gbuffer and has yet to snapshot depth for the hand and translucents.
    @Inject(method = "beginHand", at = @At("HEAD"))
    private void cmi$drawModelsBeforeDepthCopy(CallbackInfo ci) {
        CMIPackEntityMergeHook.render();
    }
}
