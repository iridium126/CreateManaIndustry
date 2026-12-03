package com.iridium126.createmanaindustry.client.render.amethystthruster;

import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.AmethystThrusterBlockEntity;
import dev.ryanhcode.sable.Sable;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.IdentityHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;

/** Render-thread index of loaded world thrusters. Sable owns the actor index in its plot grid. */
public final class AmethystThrusterWorldIndex {
    private static final IdentityHashMap<ClientLevel, Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<AmethystThrusterBlockEntity>>>
            LEVELS = new IdentityHashMap<>();

    private AmethystThrusterWorldIndex() {}

    public static void loaded(AmethystThrusterBlockEntity thruster) {
        if (!(thruster.getLevel() instanceof ClientLevel level)) return;
        var pos = thruster.getBlockPos();
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        if (Sable.HELPER.isInPlotGrid(level, x, z)) return;
        LEVELS.computeIfAbsent(level, ignored -> new Long2ObjectOpenHashMap<>())
                .computeIfAbsent(ChunkPos.asLong(x, z), ignored -> new Long2ObjectOpenHashMap<>())
                .put(pos.asLong(), thruster);
    }

    public static void removed(AmethystThrusterBlockEntity thruster) {
        var chunks = LEVELS.get(thruster.getLevel());
        if (chunks == null) return;
        var pos = thruster.getBlockPos();
        long chunkKey = ChunkPos.asLong(pos);
        var thrusters = chunks.get(chunkKey);
        if (thrusters == null) return;
        thrusters.remove(pos.asLong(), thruster);
        if (thrusters.isEmpty()) chunks.remove(chunkKey);
        if (chunks.isEmpty()) LEVELS.remove(thruster.getLevel());
    }

    public static void unload(ClientLevel level) {
        LEVELS.remove(level);
    }

    static Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<AmethystThrusterBlockEntity>> chunks(ClientLevel level) {
        return LEVELS.get(level);
    }
}
