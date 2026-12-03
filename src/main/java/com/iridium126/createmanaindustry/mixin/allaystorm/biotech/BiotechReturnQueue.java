package com.iridium126.createmanaindustry.mixin.allaystorm.biotech;

import com.iridium126.createmanaindustry.content.allaystorm.BiotechPortAccess;
import com.nobodiiiii.createbiotech.content.allay.block.allayport.AllayPortBlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Deque;

// The queue and its entry type are package-private. Expose only the commit operation.
@Pseudo
@Mixin(targets = "com.nobodiiiii.createbiotech.content.allay.block.allayport.AllayPortReturnQueue", remap = false)
abstract class BiotechReturnQueue {
    @Shadow @Final private AllayPortBlockEntity port;
    @Shadow @Final private Deque<?> pendingReturnCarriers;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void cmi$bindPort(CallbackInfo ci) {
        ((BiotechPortAccess) port).cmi$bindReturnRemoval(pendingReturnCarriers::pollFirst);
    }
}
