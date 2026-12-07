package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.RamTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(RamTarget.class)
abstract class PartitionRamMixin {
    @WrapOperation(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/goat/Goat;J)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean cmi$partitionRam(LivingEntity target, DamageSource source, float amount, Operation<Boolean> original,
            @Share("cmi$blocked") LocalBooleanRef blocked) {
        blocked.set(source.getEntity() != null && PartitionCombat.melee(source.getEntity(), target));
        return !blocked.get() && original.call(target, source, amount);
    }

    @WrapOperation(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/goat/Goat;J)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
    private void cmi$partitionRamPush(LivingEntity target, double strength, double x, double z, Operation<Void> original,
            @Share("cmi$blocked") LocalBooleanRef blocked) {
        if (!blocked.get()) original.call(target, strength, x, z);
    }
}
