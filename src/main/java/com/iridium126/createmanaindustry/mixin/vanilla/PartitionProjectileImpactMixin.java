package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionProjectileHit;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Projectile.class)
abstract class PartitionProjectileImpactMixin {
    @WrapOperation(method = "onHit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/Projectile;onHitBlock(Lnet/minecraft/world/phys/BlockHitResult;)V"))
    private void cmi$partitionImpact(Projectile projectile, BlockHitResult hit, Operation<Void> original) {
        if (hit instanceof PartitionProjectileHit wall) wall.arrive(projectile);
        original.call(projectile, hit);
    }

    @WrapOperation(method = "onHit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState cmi$partitionLandingState(Level level, BlockPos pos, Operation<BlockState> original,
            HitResult hit) {
        return hit instanceof PartitionProjectileHit ? Blocks.AIR.defaultBlockState() : original.call(level, pos);
    }

    @Inject(method = "onHit", at = @At("TAIL"))
    private void cmi$stopAfterPartitionImpact(HitResult hit, CallbackInfo callback) {
        var projectile = (Projectile) (Object) this;
        if (hit instanceof PartitionProjectileHit && !(projectile instanceof AbstractArrow))
            projectile.setDeltaMovement(Vec3.ZERO);
    }

    @WrapOperation(method = "onHitBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/state/BlockState;onProjectileHit(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/phys/BlockHitResult;Lnet/minecraft/world/entity/projectile/Projectile;)V"))
    private void cmi$skipRealBlockImpact(BlockState block, Level level, BlockState state, BlockHitResult hit,
            Projectile projectile, Operation<Void> original) {
        if (!(hit instanceof PartitionProjectileHit)) original.call(block, level, state, hit, projectile);
    }
}
