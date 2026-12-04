package com.iridium126.createmanaindustry.mixin.iris;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Late translucent world window before Iris composites. */
@Mixin(LevelRenderer.class)
abstract class LevelRendererWorldEffectsMixin {
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderWorldBorder(Lnet/minecraft/client/Camera;)V",
            shift = At.Shift.AFTER))
    private void cmi$renderWorldEffects(CallbackInfo ci) {
        if (CreateManaIndustry.IRIS_ACTIVE) IrisWorldEffects.render();
    }
}
