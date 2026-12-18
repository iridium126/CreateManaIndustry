package com.iridium126.createmanaindustry.mixin.allaystorm.create;

import com.iridium126.createmanaindustry.content.allaystorm.StormCrank;
import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(HandCrankBlockEntity.class)
abstract class StormCrankMixin implements StormCrank {
    @Unique private int cmi$rpm;
    @Unique private boolean cmi$detach;

    @Inject(method = "write", at = @At("TAIL"))
    private void cmi$saveDrive(CompoundTag tag, HolderLookup.Provider provider, boolean client, CallbackInfo ci) {
        if (cmi$rpm != 0 || cmi$detach) tag.putInt("StormDrive", client ? cmi$rpm : 0);
    }

    @Inject(method = "read", at = @At("TAIL"))
    private void cmi$loadDrive(CompoundTag tag, HolderLookup.Provider provider, boolean client, CallbackInfo ci) {
        cmi$rpm = client ? tag.getInt("StormDrive") : 0;
        cmi$detach = !client && tag.contains("StormDrive");
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void cmi$clearSavedSpeed(CallbackInfo ci) {
        if (!cmi$detach) return;
        cmi$detach = false;
        var crank = (HandCrankBlockEntity) (Object) this;
        crank.inUse = 0;
        crank.updateGeneratedRotation();
    }

    @Override public void cmi$drive(int rpm) {
        if (rpm == cmi$rpm) return;
        cmi$detach = false;
        cmi$rpm = rpm;
        var crank = (HandCrankBlockEntity) (Object) this;
        crank.inUse = 0;
        crank.updateGeneratedRotation();
    }

    @Inject(method = "getGeneratedSpeed", at = @At("HEAD"), cancellable = true)
    private void cmi$generated(CallbackInfoReturnable<Float> ci) {
        if (cmi$rpm != 0) ci.setReturnValue((float) cmi$rpm);
    }
}
