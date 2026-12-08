package com.iridium126.createmanaindustry.braid.mixin;

import io.wispforest.owo.braid.core.BraidWindowScheduler;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class WindowFrameMixin {
    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay()V"))
    private void cmi$drawBraidWindows(boolean renderLevel, CallbackInfo callback) {
        BraidWindowScheduler.cmi$frame();
    }
}
