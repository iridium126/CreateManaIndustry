package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/**
 * Water refill for blast craters.
 *
 * <p>Ground craters resolve one surface level per column from rim contacts, then flood the carved
 * cells below that level. Beam and underground cavities keep the bounded breadth-first search.
 */
final class BlastWater {
    static final int BFS_LIMIT = 16_384;
    static final int FILL_CELLS = 16_384;
    private static final Direction[] DIRECTIONS = Direction.values();

    private BlastWater() {}

    record Contact(long column, int y) {}

    static long column(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    static int columnX(long column) {
        return (int) (column >> 32);
    }

    static int columnZ(long column) {
        return (int) column;
    }

    static boolean isWater(BlockState state) {
        return state.liquid() && state.getFluidState().is(FluidTags.WATER);
    }

    static void place(ServerLevel level, Map.Entry<BlockPos, FluidState> entry, Predicate<BlockPos> mask) {
        BlockPos pos = entry.getKey();
        if (StormBlast.loaded(level, pos) && level.isEmptyBlock(pos) && mask.test(pos)
                && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING))
            level.setBlockAndUpdate(pos, entry.getValue().createLegacyBlock());
    }

    /** Old breadth-first refill, kept for beams and geode footprints, with a hard visit limit. */
    static Map<BlockPos, FluidState> breadthFirst(ServerLevel level, List<BlockPos> cells, LongSet approved,
                                                  Predicate<BlockPos> mask) {
        if (approved.isEmpty()) return Map.of();
        var seeds = new ArrayList<FluidHead>();
        var seenSeeds = new LongOpenHashSet();
        for (var cell : cells) for (var direction : DIRECTIONS) {
            BlockPos pos = cell.relative(direction);
            if (!seenSeeds.add(pos.asLong()) || !StormBlast.loaded(level, pos)) continue;
            var state = level.getBlockState(pos);
            var fluid = state.getFluidState();
            if (fluid.isSource() && isWater(state)) seeds.add(new FluidHead(pos, fluid));
        }
        if (seeds.isEmpty()) return Map.of();
        seeds.sort(Comparator.comparingInt((FluidHead source) -> source.pos.getY()).reversed());
        var refill = new HashMap<BlockPos, FluidState>();
        var seen = new LongOpenHashSet();
        var queue = new ArrayDeque<BlockPos>();
        for (var seed : seeds) {
            queue.add(seed.pos);
            while (!queue.isEmpty()) {
                if (seen.size() >= BFS_LIMIT) return refill;
                BlockPos pos = queue.removeFirst();
                for (var direction : DIRECTIONS) {
                    BlockPos neighbor = pos.relative(direction);
                    if (neighbor.getY() > seed.pos.getY()
                            || seen.contains(neighbor.asLong()) || !StormBlast.loaded(level, neighbor)
                            || !mask.test(neighbor)) continue;
                    var state = level.getBlockState(neighbor);
                    boolean cavity = approved.contains(neighbor.asLong());
                    if (!isWater(state) && (!cavity || state.liquid())) continue;
                    seen.add(neighbor.asLong());
                    if (cavity) refill.put(neighbor, seed.fluid);
                    queue.addLast(neighbor);
                }
            }
        }
        return refill;
    }

    /**
     * Resolves a water surface per carved column. Contacts are the carved cells that touched a
     * source block; the level propagates across adjacent columns that have carved cells.
     */
    static Ground prepare(LongSet columns, List<Contact> contacts) {
        var levels = new Long2IntOpenHashMap();
        levels.defaultReturnValue(Integer.MIN_VALUE);
        if (contacts.isEmpty() || columns.isEmpty()) return new Ground(levels);
        var queue = new ArrayDeque<Long>();
        for (var contact : contacts) {
            if (contact.y() <= levels.get(contact.column())) continue;
            levels.put(contact.column(), contact.y());
            queue.addLast(contact.column());
        }
        while (!queue.isEmpty()) {
            long column = queue.removeFirst();
            int y = levels.get(column);
            int x = columnX(column), z = columnZ(column);
            for (var direction : Direction.Plane.HORIZONTAL) {
                long neighbor = column(x + direction.getStepX(), z + direction.getStepZ());
                if (!columns.contains(neighbor) || levels.get(neighbor) >= y) continue;
                levels.put(neighbor, y);
                queue.addLast(neighbor);
            }
        }
        return new Ground(levels);
    }

    static final class Ground {
        private final Long2IntOpenHashMap levels;

        private Ground(Long2IntOpenHashMap levels) {
            this.levels = levels;
        }

        boolean isEmpty() {
            return levels.isEmpty();
        }

        /** Returns the next unprocessed index into {@code removed}. */
        int fill(ServerLevel level, List<BlockPos> removed, int start, Predicate<BlockPos> mask,
                 BooleanSupplier timeLeft) {
            int budget = FILL_CELLS;
            while (start < removed.size() && budget-- > 0 && timeLeft.getAsBoolean()) {
                BlockPos pos = removed.get(start++);
                int surface = levels.get(column(pos.getX(), pos.getZ()));
                if (pos.getY() > surface) continue;
                if (level.isEmptyBlock(pos) && mask.test(pos)
                        && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING))
                    level.setBlockAndUpdate(pos, Blocks.WATER.defaultBlockState());
            }
            return start;
        }
    }

    private record FluidHead(BlockPos pos, FluidState fluid) {}
}
