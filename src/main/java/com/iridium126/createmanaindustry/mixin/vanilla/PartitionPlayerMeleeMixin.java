package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Player.class)
abstract class PartitionPlayerMeleeMixin {
    @WrapOperation(method = "attack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;isAttackable()Z"))
    private boolean cmi$partitionPrimary(Entity target, Operation<Boolean> original) {
        return original.call(target) && !PartitionCombat.melee((Player) (Object) this, target);
    }

    @WrapOperation(method = "attack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Player;distanceToSqr(Lnet/minecraft/world/entity/Entity;)D"))
    private double cmi$partitionSweep(Player attacker, Entity target, Operation<Double> original) {
        double distance = original.call(attacker, target);
        double reach = attacker.entityInteractionRange();
        return distance < reach * reach && PartitionCombat.melee(attacker, target) ? Double.POSITIVE_INFINITY : distance;
    }
}
