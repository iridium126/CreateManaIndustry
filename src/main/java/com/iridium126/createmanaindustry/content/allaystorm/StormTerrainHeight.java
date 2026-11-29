package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2IntLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.Heightmap;

/** Live four-block tiles with an asynchronous, chunkless fallback. Owned by the level thread. */
final class StormTerrainHeight {
    static final int TILE = 4, UNKNOWN = Integer.MAX_VALUE;
    private static final int CACHE_SIZE = 16_384, BATCH = 128, MAX_REQUESTS = 4096;
    private static final Heightmap.Types LIVE = Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
    private static final java.util.concurrent.Executor WORKER = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("cmi-storm-height").factory());
    private final ServerLevel level;
    private final Long2IntOpenHashMap live = new Long2IntOpenHashMap();
    private final Long2IntLinkedOpenHashMap base = new Long2IntLinkedOpenHashMap();
    private final LongLinkedOpenHashSet requested = new LongLinkedOpenHashSet();
    private final LongOpenHashSet computing = new LongOpenHashSet();
    private CompletableFuture<Long2IntOpenHashMap> work;
    private long tick = Long.MIN_VALUE;

    StormTerrainHeight(ServerLevel level) {
        this.level = level;
        live.defaultReturnValue(UNKNOWN);
        base.defaultReturnValue(UNKNOWN);
    }

    void begin(long now) {
        if (tick == now) return;
        tick = now;
        live.clear();
        if (work == null || !work.isDone()) return;
        if (!work.isCompletedExceptionally()) {
            work.join().long2IntEntrySet().fastForEach(e -> base.putAndMoveToLast(e.getLongKey(), e.getIntValue()));
            while (base.size() > CACHE_SIZE) base.removeFirstInt();
        }
        work = null;
        computing.clear();
    }

    int height(int x, int z) {
        x = Math.floorDiv(x, TILE) * TILE;
        z = Math.floorDiv(z, TILE) * TILE;
        long key = ChunkPos.asLong(x, z);
        int cached = live.get(key);
        if (cached != UNKNOWN) return cached;
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) {
            int estimate = base.getAndMoveToLast(key);
            if (estimate == UNKNOWN && requested.size() < MAX_REQUESTS && !computing.contains(key)) requested.add(key);
            return estimate;
        }
        int height = level.getMinBuildHeight();
        for (int dx = 0; dx < TILE; dx++) for (int dz = 0; dz < TILE; dz++)
            height = Math.max(height, chunk.getHeight(LIVE, (x + dx) & 15, (z + dz) & 15) + 1);
        live.put(key, height);
        return height;
    }

    void submit() {
        if (work != null || requested.isEmpty()) return;
        var source = level.getChunkSource();
        var generator = source.getGenerator();
        var random = source.randomState();
        var limits = LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight());
        long[] tiles = new long[Math.min(BATCH, requested.size())];
        for (int i = 0; i < tiles.length; i++) {
            tiles[i] = requested.removeFirstLong();
            computing.add(tiles[i]);
        }
        work = CompletableFuture.supplyAsync(() -> {
            var answers = new Long2IntOpenHashMap(tiles.length);
            for (long key : tiles) {
                int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
                int height = limits.getMinBuildHeight();
                for (int dx = 0; dx < TILE; dx += TILE - 1) for (int dz = 0; dz < TILE; dz += TILE - 1)
                    height = Math.max(height, generator.getBaseHeight(x + dx, z + dz,
                            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, limits, random));
                answers.put(key, Math.max(height, generator.getBaseHeight(x + 2, z + 2,
                        Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, limits, random)));
            }
            return answers;
        }, WORKER);
    }

    void clear() {
        if (work != null) work.cancel(false);
        work = null;
        computing.clear();
        requested.clear();
        live.clear();
        base.clear();
    }
}
