package com.iridium126.createmanaindustry.mixin.render;

import com.iridium126.createmanaindustry.client.render.mist.MistClientHandler;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class MistChunkMixin {
    @Inject(method="setBlockState", at=@At("RETURN"))
    private void cmi$mistChanged(BlockPos pos, BlockState state, boolean moving,
                                 CallbackInfoReturnable<BlockState> result) {
        if (result.getReturnValue() != null && ((LevelChunk)(Object)this).getLevel() instanceof ClientLevel level)
            MistClientHandler.blockChanged(level,pos);
    }
}
