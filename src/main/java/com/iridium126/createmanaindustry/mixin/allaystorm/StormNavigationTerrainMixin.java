package com.iridium126.createmanaindustry.mixin.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
abstract class StormNavigationTerrainMixin {
    @Shadow @Final private Level level;

    @Inject(method = "setBlockState", at = @At("HEAD"), cancellable = true)
    private void cmi$impactLock(BlockPos pos, BlockState state, boolean moving,
                                CallbackInfoReturnable<BlockState> result) {
        if (com.iridium126.createmanaindustry.content.allaystorm.StormImpactGuard.blocked(level,pos))
            result.setReturnValue(null);
    }

    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void cmi$terrainChanged(BlockPos pos, BlockState state, boolean moving,
                                   CallbackInfoReturnable<BlockState> result) {
        if (result.getReturnValue() != null && level instanceof ServerLevel server
                && server.getServer().isSameThread()) AllayStormManager.navigationTerrainChanged(server, pos);
    }
}
