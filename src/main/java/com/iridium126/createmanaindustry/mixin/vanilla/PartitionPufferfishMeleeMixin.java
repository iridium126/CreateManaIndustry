package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Pufferfish;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Pufferfish.class)
abstract class PartitionPufferfishMeleeMixin {
    @WrapOperation(method = "touch", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Mob;hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean cmi$partitionContactMob(Mob target, DamageSource source, float damage, Operation<Boolean> original) {
        return !PartitionCombat.melee((Entity) (Object) this, target) && original.call(target, source, damage);
    }

    @WrapOperation(method = "playerTouch", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Player;hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean cmi$partitionContactPlayer(Player target, DamageSource source, float damage, Operation<Boolean> original) {
        return !PartitionCombat.melee((Entity) (Object) this, target) && original.call(target, source, damage);
    }
}
