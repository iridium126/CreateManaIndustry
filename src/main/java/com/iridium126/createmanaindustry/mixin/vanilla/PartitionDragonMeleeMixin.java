package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EnderDragon.class)
abstract class PartitionDragonMeleeMixin {
    @WrapOperation(method = "aiStep", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/boss/enderdragon/EnderDragon;hurt(Ljava/util/List;)V"))
    private void cmi$partitionBite(EnderDragon dragon, List<Entity> targets, Operation<Void> original) {
        if (com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager.active(dragon.level()))
            targets.removeIf(target -> PartitionCombat.melee(dragon, target));
        original.call(dragon, targets);
    }

    @WrapOperation(method = "aiStep", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/boss/enderdragon/EnderDragon;knockBack(Lnet/minecraft/server/level/ServerLevel;Ljava/util/List;)V"))
    private void cmi$partitionWing(EnderDragon dragon, net.minecraft.server.level.ServerLevel level, List<Entity> targets,
            Operation<Void> original) {
        if (com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager.active(level))
            targets.removeIf(target -> PartitionCombat.melee(dragon, target));
        original.call(dragon, level, targets);
    }
}
