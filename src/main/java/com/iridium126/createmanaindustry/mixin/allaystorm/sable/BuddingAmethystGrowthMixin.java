package com.iridium126.createmanaindustry.mixin.allaystorm.sable;

import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.AmethystThrusterBlock;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.BuddingAmethystBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BuddingAmethystBlock.class)
abstract class BuddingAmethystGrowthMixin {
    @WrapOperation(method = "randomTick", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/server/level/ServerLevel;setBlockAndUpdate(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean cmi$skipNozzleGrowth(ServerLevel level, BlockPos pos, BlockState growth,
                                         Operation<Boolean> original, @Local(argsOnly = true) BlockState budding,
                                         @Local Direction direction) {
        if (budding.getBlock() instanceof AmethystThrusterBlock
                && budding.getValue(AmethystThrusterBlock.FACING) == direction) {
            return false;
        }
        return original.call(level, pos, growth);
    }
}
