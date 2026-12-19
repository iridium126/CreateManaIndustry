package com.iridium126.createmanaindustry.mixin.allaystorm.create;

import com.iridium126.createmanaindustry.content.allaystorm.StormCrank;
import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;
import com.simibubi.create.content.kinetics.base.GeneratingKineticBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(HandCrankBlockEntity.class)
abstract class StormCrankMixin extends GeneratingKineticBlockEntity implements StormCrank {
    protected StormCrankMixin(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type,pos,state);
    }

    @Unique private float cmi$capacity;

    @Override public float calculateAddedStressCapacity() {
        return lastCapacityProvided = Math.max(super.calculateAddedStressCapacity(),cmi$capacity);
    }

    @Unique private int cmi$rpm;
    @Unique private boolean cmi$detach;

    @Inject(method = "write", at = @At("TAIL"))
    private void cmi$saveDrive(CompoundTag tag, HolderLookup.Provider provider, boolean client, CallbackInfo ci) {
        if (cmi$rpm != 0 || cmi$detach) tag.putInt("StormDrive", client ? cmi$rpm : 0);
    }

    @Inject(method = "read", at = @At("TAIL"))
    private void cmi$loadDrive(CompoundTag tag, HolderLookup.Provider provider, boolean client, CallbackInfo ci) {
        cmi$capacity = 0;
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

    @Override public void cmi$drive(int rpm, float capacity) {
        if (rpm == cmi$rpm && capacity == cmi$capacity) return;
        cmi$capacity = capacity;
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
