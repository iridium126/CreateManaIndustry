package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

final class StormRingNavigation {
    // Ring radius, body dimensions and readiness tolerance.
    static final double SIDE = 2.5, BELOW = 2.25, ABOVE = 2.75;
    static final int CELL = 2, ATTACK_MARGIN = 24, DRILL_MARGIN = 32;
    private static final int LIMIT = 2048;
    private static final CollisionContext COLLISION = CollisionContext.empty();

    private StormRingNavigation() {}

    static boolean clear(Terrain terrain, Vec3 from, Vec3 to) {
        int pieces = Math.max(1, Mth.ceil(from.distanceTo(to)));
        Vec3 low = from;
        for (int i = 1; i <= pieces; i++) {
            Vec3 high = from.lerp(to, i / (double) pieces);
            AABB envelope = new AABB(low, high).inflate(SIDE, 0, SIDE).expandTowards(0, -BELOW, 0)
                    .expandTowards(0, ABOVE, 0);
            if (!terrain.clear(envelope)) return false;
            low = high;
        }
        return true;
    }

    static BlockHitResult hit(Terrain terrain, Vec3 from, Vec3 to) {
        return hit(terrain, from, to, LongSet.of());
    }

    // A chamber can have stone trapped between stacked wings. Only its
    // surveyed cargo is transparent to the cutting ray, never to the ring.
    static BlockHitResult hit(Terrain terrain, Vec3 from, Vec3 to, LongSet cargo) {
        return BlockGetter.traverseBlocks(from, to, terrain, (view, pos) -> {
            long key = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
            if (!view.loaded(key))
                return BlockHitResult.miss(pos.clampLocationWithin(from),
                        Direction.getNearest(from.x - to.x, from.y - to.y, from.z - to.z), pos.immutable());
            if (cargo.contains(pos.asLong())) return null;
            BlockState state = view.getBlockState(pos);
            var hit = view.clipWithInteractionOverride(from, to, pos, state.getCollisionShape(view, pos, COLLISION), state);
            return hit == null ? null : hit.withPosition(pos.immutable());
        }, view -> BlockHitResult.miss(to,
                Direction.getNearest(from.x - to.x, from.y - to.y, from.z - to.z), BlockPos.containing(to)));
    }

    static final class Terrain implements BlockGetter {
        private final ServerLevel level;
        private final int minY, height;
        private final double minX, maxX, minZ, maxZ;
        private final AABB snapshot;
        private final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<PalettedContainer<BlockState>>> chunks;

        Terrain(ServerLevel level) { this(level, null); }

        Terrain(ServerLevel level, AABB snapshot) {
            var border = level.getWorldBorder();
            minX = border.getMinX();
            minZ = border.getMinZ();
            maxX = border.getMaxX();
            maxZ = border.getMaxZ();
            minY = level.getMinBuildHeight();
            height = level.getHeight();
            this.snapshot = snapshot;
            this.level = snapshot == null ? level : null;
            chunks = snapshot == null ? null : new Long2ObjectOpenHashMap<>();
            if (snapshot == null) return;
            int minSection = Math.max(minY >> 4, Mth.floor(snapshot.minY) >> 4);
            int maxSection = Math.min((getMaxBuildHeight() - 1) >> 4, Mth.floor(snapshot.maxY) >> 4);
            for (int x = Mth.floor(snapshot.minX) >> 4; x <= Mth.floor(snapshot.maxX) >> 4; x++)
                for (int z = Mth.floor(snapshot.minZ) >> 4; z <= Mth.floor(snapshot.maxZ) >> 4; z++) {
                    var chunk = level.getChunkSource().getChunkNow(x, z);
                    if (chunk == null) continue;
                    var sections = new Long2ObjectOpenHashMap<PalettedContainer<BlockState>>();
                    for (int y = minSection; y <= maxSection; y++) {
                        var section = chunk.getSection(chunk.getSectionIndex(y << 4));
                        if (!section.hasOnlyAir()) sections.put(y, section.getStates().copy());
                    }
                    chunks.put(ChunkPos.asLong(x, z), sections);
                }
        }

        boolean loaded(long key) {
            return chunks == null ? level.getChunkSource().getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key)) != null
                    : chunks.containsKey(key);
        }

        boolean current(ServerLevel level, it.unimi.dsi.fastutil.longs.Long2LongMap edits, long revision) {
            for (int x = Mth.floor(snapshot.minX) >> 4; x <= Mth.floor(snapshot.maxX) >> 4; x++)
                for (int z = Mth.floor(snapshot.minZ) >> 4; z <= Mth.floor(snapshot.maxZ) >> 4; z++) {
                    long key = ChunkPos.asLong(x, z);
                    if (edits.get(key) > revision || loaded(key) != (level.getChunkSource().getChunkNow(x, z) != null))
                        return false;
                }
            return true;
        }

        @Override public int getMinBuildHeight() { return minY; }
        @Override public int getHeight() { return height; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) {
            if (level == null) return null;
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            return chunk == null ? null : chunk.getBlockEntity(pos);
        }

        @Override public BlockState getBlockState(BlockPos pos) {
            long key = ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunks == null) {
                var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                return chunk == null ? Blocks.AIR.defaultBlockState() : chunk.getBlockState(pos);
            }
            var sections = chunks.get(key);
            var section = sections == null ? null : sections.get(pos.getY() >> 4);
            return section == null ? Blocks.AIR.defaultBlockState()
                    : section.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

        boolean clear(AABB box) {
            return clear(box, false);
        }

        boolean clearVoxels(AABB box) {
            return clear(box, true);
        }

        private boolean clear(AABB box, boolean voxels) {
            if (box.minX < minX || box.maxX > maxX || box.minZ < minZ || box.maxZ > maxZ || box.minY < minY)
                return false;
            int bx = Mth.floor(box.minX), ex = Mth.ceil(box.maxX) - 1;
            int bz = Mth.floor(box.minZ), ez = Mth.ceil(box.maxZ) - 1;
            int by = Math.max(minY, Mth.floor(box.minY) - (voxels ? 0 : 1));
            int ey = Math.min(getMaxBuildHeight() - 1, Mth.ceil(box.maxY) - 1);
            var pos = new BlockPos.MutableBlockPos();
            for (int cx = bx >> 4; cx <= ex >> 4; cx++) for (int cz = bz >> 4; cz <= ez >> 4; cz++) {
                long key = ChunkPos.asLong(cx, cz);
                var live = chunks == null ? level.getChunkSource().getChunkNow(cx, cz) : null;
                var stored = chunks == null ? null : chunks.get(key);
                if (live == null && stored == null) return false;
                for (int sy = by >> 4; sy <= ey >> 4; sy++) {
                    var liveSection = live == null ? null : live.getSection(live.getSectionIndex(sy << 4));
                    var storedSection = stored == null ? null : stored.get(sy);
                    if (storedSection == null && (liveSection == null || liveSection.hasOnlyAir())) continue;
                    for (int y = Math.max(by, sy << 4); y <= Math.min(ey, (sy << 4) + 15); y++)
                        for (int z = Math.max(bz, cz << 4); z <= Math.min(ez, (cz << 4) + 15); z++)
                            for (int x = Math.max(bx, cx << 4); x <= Math.min(ex, (cx << 4) + 15); x++) {
                                var state = liveSection == null ? storedSection.get(x & 15, y & 15, z & 15)
                                        : liveSection.getBlockState(x & 15, y & 15, z & 15);
                                if (state.isAir()) continue;
                                var shape = state.getCollisionShape(this, pos.set(x, y, z), COLLISION);
                                if (shape.isEmpty()) continue;
                                if (voxels) return false;
                                for (AABB part : shape.toAabbs()) if (part.move(x, y, z).intersects(box)) return false;
                            }
                }
            }
            return true;
        }
    }

    private record Node(BlockPos cell, int cost, double remaining, Node parent) {}

    static final class Search {
        final Vec3 from, goal;
        private final AABB bounds;
        private final Long2ObjectOpenHashMap<Node> best = new Long2ObjectOpenHashMap<>();
        private final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.<Node>comparingDouble(n -> n.cost + n.remaining)
                .thenComparingDouble(Node::remaining).thenComparingLong(n -> n.cell.asLong()));
        private int expanded;
        private List<Vec3> route = List.of();

        Search(Vec3 from, Vec3 goal, int margin) {
            this.from = from;
            this.goal = goal;
            bounds = new AABB(from, goal).inflate(margin);
            Node start = new Node(BlockPos.ZERO, 0, from.distanceTo(goal), null);
            best.put(0, start);
            open.add(start);
        }

        List<Vec3> route() { return route; }
        Vec3 point(BlockPos cell) { return from.add(cell.getX() * CELL, cell.getY() * CELL, cell.getZ() * CELL); }

        boolean advance(Terrain terrain, int budget) {
            int stop = Math.min(LIMIT, expanded + budget);
            while (expanded < stop && !open.isEmpty()) {
                Node current = open.remove();
                if (best.get(current.cell.asLong()) != current) continue;
                expanded++;
                Vec3 origin = point(current.cell);
                if (current.remaining <= CELL * 2 && clear(terrain, origin, goal)) {
                    route = simplify(terrain, current);
                    return true;
                }
                for (Direction side : Direction.values()) {
                    BlockPos cell = current.cell.relative(side);
                    Vec3 position = point(cell);
                    if (!bounds.contains(position)) continue;
                    long key = cell.asLong();
                    int cost = current.cost + CELL;
                    Node previous = best.get(key);
                    if ((previous != null && previous.cost <= cost) || !clear(terrain, origin, position)) continue;
                    Node next = new Node(cell, cost, position.distanceTo(goal), current);
                    best.put(key, next);
                    open.add(next);
                }
            }
            return open.isEmpty() || expanded >= LIMIT;
        }

        private List<Vec3> simplify(Terrain terrain, Node end) {
            var path = new ArrayList<Vec3>();
            for (Node node = end; node.parent != null; node = node.parent) path.add(point(node.cell));
            Collections.reverse(path);
            path.add(goal);
            var simplified = new ArrayList<Vec3>();
            Vec3 origin = from;
            int start = 0;
            while (start < path.size()) {
                int next = path.size() - 1;
                while (next > start && !clear(terrain, origin, path.get(next))) next--;
                origin = path.get(next);
                simplified.add(origin);
                start = next + 1;
            }
            return List.copyOf(simplified);
        }
    }
}
