package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionProjectileHit;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FireworkRocketEntity.class)
abstract class PartitionFireworkMixin {
    @WrapOperation(method = "onHitBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;entityInside(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)V"))
    private void cmi$onlyEnterRealBlocks(BlockState state, Level level, BlockPos pos, Entity rocket,
            Operation<Void> original, BlockHitResult hit) {
        if (!(hit instanceof PartitionProjectileHit)) original.call(state, level, pos, rocket);
    }

    @WrapOperation(method = "dealExplosionDamage", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean cmi$shieldRocketBlast(LivingEntity target, DamageSource source, float damage, Operation<Boolean> original) {
        var rocket = (FireworkRocketEntity) (Object) this;
        return !PartitionCombat.blast(rocket.level(), rocket.position(), target) && original.call(target, source, damage);
    }
}
