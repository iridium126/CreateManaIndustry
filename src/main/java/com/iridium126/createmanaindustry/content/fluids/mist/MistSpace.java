package com.iridium126.createmanaindustry.content.fluids.mist;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import dev.ryanhcode.sable.Sable;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Plot block positions are unique within a level. Pin each moving entry to its original owner. */
public final class MistSpace {
    private MistSpace() {}

    public static UUID owner(Level level, BlockPos p) {
        if (level == null || !CreateManaIndustry.SABLE_ACTIVE) return null;
        return Bridge.owner(level, p);
    }

    static final class Bridge {
        static UUID owner(Level level, BlockPos p) {
            var sub = Sable.HELPER.getContaining(level, p);
            return sub == null || sub.isRemoved() ? null : sub.getUniqueId();
        }

        static Vec3 project(Level level, BlockPos p, UUID id, boolean render) {
            var sub = Sable.HELPER.getContaining(level, p);
            if (sub == null || sub.isRemoved() || !id.equals(sub.getUniqueId())) return null;
            return (render && sub instanceof dev.ryanhcode.sable.sublevel.ClientSubLevel client ? client.renderPose() : sub.logicalPose()).transformPosition(Vec3.atCenterOf(p));
        }
    }

    public static Vec3 render(Level level, BlockPos p, UUID id) {
        return id == null ? Vec3.atCenterOf(p) : level == null ? null : Bridge.project(level, p, id, true);
    }

    static final class Source {
        final UUID owner;
        final BlockPos pos;
        Vec3 world;
        long tick = Long.MIN_VALUE;

        Source(Level level, BlockPos p) {
            owner = owner(level, p);
            pos = p.immutable();
            world = Vec3.atCenterOf(pos);
        }

        boolean refresh(Level level) {
            if (owner == null) return true;
            if (tick != level.getGameTime()) {
                tick = level.getGameTime();
                world = Bridge.project(level, pos, owner, false);
            }
            return world != null;
        }
    }

    /** Each source appears once in any given horizontal cell. The Y slab and
     * sphere are checked by Query. Only moving entries are re-binned per tick. */
    static final class Index<F> {
        private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<java.util.Map<BlockPos,F>> cells =
                new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
        private final java.util.Map<BlockPos,Bounds> bounds = new java.util.HashMap<>();
        private final java.util.Set<BlockPos> large = new java.util.HashSet<>();
        private record Bounds(int x0,int z0,int x1,int z1) {}

        void remove(BlockPos pos) {
            large.remove(pos);
            var old = bounds.remove(pos);
            if (old == null) return;
            for (int x=old.x0; x<=old.x1; x++) for (int z=old.z0; z<=old.z1; z++) {
                long key = net.minecraft.world.level.ChunkPos.asLong(x,z);
                var bucket = cells.get(key);
                bucket.remove(pos);
                if (bucket.isEmpty()) cells.remove(key);
            }
        }

        void update(Level level, Source src, F field, int radius) {
            var pos = src.pos;
            if (field == null || !src.refresh(level) || radius <= 0) { remove(pos); return; }
            if (radius > 128) { remove(pos); large.add(pos); return; }
            var p = src.world;
            int x0 = cell(p.x-radius), z0 = cell(p.z-radius), x1 = cell(p.x+radius), z1 = cell(p.z+radius);
            var old = bounds.get(pos);
            if (old != null && old.x0==x0 && old.x1==x1 && old.z0==z0 && old.z1==z1
                    && cells.get(net.minecraft.world.level.ChunkPos.asLong(x0,z0)).get(pos)==field) return;
            remove(pos);
            bounds.put(pos,new Bounds(x0,z0,x1,z1));
            for (int x=x0; x<=x1; x++) for (int z=z0; z<=z1; z++)
                cells.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(x,z),
                        ignored -> new java.util.HashMap<>()).put(pos,field);
        }

        private static int cell(double coordinate) { return net.minecraft.util.Mth.floor(coordinate) >> 4; }

        java.util.Map<BlockPos,F> near(Query q, java.util.Map<BlockPos,F> all) {
            if (q.world == null) return java.util.Map.of();
            if (!large.isEmpty() || all.size() <= 4) return all;
            var bucket = cells.get(net.minecraft.world.level.ChunkPos.asLong(cell(q.world.x),cell(q.world.z)));
            return bucket == null ? java.util.Map.of() : bucket;
        }
    }

    static final class Query {
        final UUID id;
        final Level level;
        final BlockPos pos;
        final Vec3 world;

        Query(Level level, BlockPos pos) {
            this.level = level;
            this.pos = pos;
            id = owner(level, pos);
            world = id == null ? Vec3.atCenterOf(pos) : Bridge.project(level, pos, id, false);
        }

        double distance(Source src, int radius) {
            if (world == null || !src.refresh(level)) return Double.POSITIVE_INFINITY;
            if (java.util.Objects.equals(id, src.owner)) return Math.sqrt(pos.distSqr(src.pos));
            Vec3 center = src.world;
            if (Math.abs(center.x - world.x) > radius || Math.abs(center.y - world.y) > radius
                    || Math.abs(center.z - world.z) > radius) return Double.POSITIVE_INFINITY;
            // Sable poses are rigid. Distance between transformed centres equals the
            // inverse-projected distance, without a second transform per candidate.
            return center.distanceTo(world);
        }
    }
}
