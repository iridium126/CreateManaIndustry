package com.iridium126.createmanaindustry.mixin.allaystorm;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChunkMap.class)
public interface StormLoadedChunks {
    @Invoker("getChunks")
    Iterable<ChunkHolder> cmi$loadedChunkHolders();
}
