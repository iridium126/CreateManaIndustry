package com.iridium126.createmanaindustry.mixin;

import com.iridium126.createmanaindustry.client.particles.engine.ClientFrameCapture;
import com.iridium126.createmanaindustry.client.particles.engine.FrameCpuTimeline.Phase;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleChainCapture;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.OptixQueryWorker;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class ParticleClientFrameMixin {
    @WrapMethod(method = "runTick(Z)V")
    private void cmi$fullFrame(boolean render, Operation<Void> original) {
        var capture = ClientFrameCapture.INSTANCE;
        boolean busy = capture.busy();
        long head = busy ? System.nanoTime() : 0;
        if (OptixQueryWorker.resourcesRetiring()) OptixQueryWorker.retire();
        ParticleChainCapture.INSTANCE.poll();
        if (!busy) {
            original.call(render);
            return;
        }
        boolean success = false;
        try {
            capture.begin(head);
            original.call(render);
            success = true;
        } finally {
            capture.end(success);
        }
    }
    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay()V"))
    private void cmi$beforeSwap(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.beforeDisplay();
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"))
    private void cmi$beforeTasks(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.TASKS);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;runAllTasks()V", shift = At.Shift.AFTER))
    private void cmi$afterTasks(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.TICK_LOOP);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;tick()V"))
    private void cmi$beforeTick(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.TICK);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;tick()V", shift = At.Shift.AFTER))
    private void cmi$afterTick(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.TICK_LOOP);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/sounds/SoundManager;updateSource(Lnet/minecraft/client/Camera;)V"))
    private void cmi$beforeSound(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.SOUND_AND_SETUP);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/MouseHandler;handleAccumulatedMovement()V"))
    private void cmi$beforeMouse(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.INPUT_AND_HOOKS);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V"))
    private void cmi$beforeGame(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.GAME_PRE);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;render(Lnet/minecraft/client/DeltaTracker;Z)V", shift = At.Shift.AFTER))
    private void cmi$afterGame(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.POST_HOOKS);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;unbindWrite()V"))
    private void cmi$beforeBlit(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.BLIT);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/Window;updateDisplay()V", shift = At.Shift.AFTER))
    private void cmi$afterDisplay(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.POST_DISPLAY);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;limitDisplayFPS(I)V"))
    private void cmi$beforeLimit(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.LIMITER);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;limitDisplayFPS(I)V", shift = At.Shift.AFTER))
    private void cmi$afterLimit(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.TAIL);
    }

    @Inject(method = "runTick(Z)V", at = @At(value = "INVOKE",
            target = "Ljava/lang/Thread;yield()V"))
    private void cmi$beforeYield(boolean render, CallbackInfo ci) {
        ClientFrameCapture.INSTANCE.phase(Phase.TAIL);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void cmi$releaseCaptures(CallbackInfo ci) {
        try {
            ClientFrameCapture.INSTANCE.close();
        } finally {
            ParticleChainCapture.INSTANCE.close();
        }
    }
}
