package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import static com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry.BEAM_RANGE;

record StormRingDrill(int shaft, BlockPos block, Vec3 mouth, double radius, BooleanSupplier valid,
                      Predicate<BlockPos> mask, Consumer<StormBlast.Result> completion) {
    // Ring radius plus a member's dimensions and the client readiness tolerance.
    private static final double SIDE = 2.5, BELOW = 2.25, ABOVE = 2.75;
    private static final double MIN_DOWN = Math.sqrt(3) * .5;
    static final double STATION_GAP_SQUARED = 36;
    private static final double[] STOP_DISTANCES = {44, 40, 37, 32, 28, 24, 20, 16, 12, 8};
    private static final CollisionContext COLLISION = CollisionContext.empty();

    record Approach(Vec3 target, Vec3 stop, double standOff) {}

    Vec3 target(ServerLevel level) {
        var chunk = level.getChunkSource().getChunkNow(block.getX() >> 4, block.getZ() >> 4);
        if (chunk == null || !valid.getAsBoolean() || !mask.test(block)) return null;
        var shape = chunk.getBlockState(block).getCollisionShape(level, block, COLLISION);
        if (shape.isEmpty()) return null;
        // Aim inside an occupied part of slabs, stairs and other multipart shapes.
        var solid = shape.toAabbs().stream().max(Comparator.comparingDouble(
                box -> box.getXsize() * box.getYsize() * box.getZsize())).orElseThrow();
        return solid.getCenter().add(block.getX(), block.getY(), block.getZ());
    }

    List<Approach> stations(Vec3 assembly, Vec3 target, Predicate<Vec3> available) {
        Vec3 delta = target.subtract(assembly);
        double distance = delta.length();
        if (distance <= 8 || -delta.y < distance * MIN_DOWN) return List.of();
        Vec3 axis = delta.scale(1 / distance);
        var stations = new ArrayList<Approach>();
        double previous = Double.POSITIVE_INFINITY;
        for (double preferred : STOP_DISTANCES) {
            double standOff = Math.min(preferred, distance - .3);
            if (standOff >= previous) continue;
            previous = standOff;
            Vec3 stop = target.subtract(axis.scale(standOff));
            if (insideShaft(assembly, stop) && available.test(stop))
                stations.add(new Approach(target, stop, standOff));
        }
        stations.sort(Comparator.<Approach>comparingDouble(a -> a.stop.y < mouth.y ? 1 : 0)
                .thenComparingDouble(a -> a.standOff >= 37 ? 0 : 1)
                .thenComparingDouble(a -> lateralSquared(a.stop))
                .thenComparingDouble(a -> -a.standOff));
        return stations;
    }

    private boolean insideShaft(Vec3 from, Vec3 to) {
        if (to.y >= mouth.y) return true;
        double rim = from.y > mouth.y ? (from.y - mouth.y) / (from.y - to.y) : 0;
        double extent = radius - SIDE;
        return extent >= 0 && lateralSquared(from.lerp(to, rim)) <= extent * extent
                && lateralSquared(to) <= extent * extent;
    }

    private double lateralSquared(Vec3 position) {
        double dx = position.x - mouth.x, dz = position.z - mouth.z;
        return dx * dx + dz * dz;
    }

    boolean clear(ServerLevel level, Vec3 from, Vec3 to) {
        if (!insideShaft(from, to)) return false;
        // Cover the segment with overlapping swept boxes. Each piece is at most a block long.
        int pieces = Math.max(1, Mth.ceil(from.distanceTo(to)));
        Vec3 low = from;
        for (int i = 1; i <= pieces; i++) {
            Vec3 high = from.lerp(to, i / (double) pieces);
            if (!clearBox(level, new AABB(low, high).inflate(SIDE, 0, SIDE)
                    .expandTowards(0, -BELOW, 0).expandTowards(0, ABOVE, 0))) return false;
            low = high;
        }
        return true;
    }

    private static boolean clearBox(ServerLevel level, AABB envelope) {
        var border = level.getWorldBorder();
        if (envelope.minX < border.getMinX() || envelope.maxX > border.getMaxX()
                || envelope.minZ < border.getMinZ() || envelope.maxZ > border.getMaxZ()
                || envelope.minY < level.getMinBuildHeight()) return false;
        int minX = Mth.floor(envelope.minX), maxX = Mth.ceil(envelope.maxX) - 1;
        int minZ = Mth.floor(envelope.minZ), maxZ = Mth.ceil(envelope.maxZ) - 1;
        // Fences and walls may extend above their owning block.
        int minY = Math.max(level.getMinBuildHeight(), Mth.floor(envelope.minY) - 1);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, Mth.ceil(envelope.maxY) - 1);
        var pos = new BlockPos.MutableBlockPos();
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
            var chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) return false;
            int x0 = Math.max(minX, cx << 4), x1 = Math.min(maxX, (cx << 4) + 15);
            int z0 = Math.max(minZ, cz << 4), z1 = Math.min(maxZ, (cz << 4) + 15);
            for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
                var section = chunk.getSection(chunk.getSectionIndex(sy << 4));
                if (section.hasOnlyAir()) continue;
                int y0 = Math.max(minY, sy << 4), y1 = Math.min(maxY, (sy << 4) + 15);
                for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++)
                    for (int x = x0; x <= x1; x++) {
                        var state = section.getBlockState(x & 15, y & 15, z & 15);
                        if (state.isAir()) continue;
                        var shape = state.getCollisionShape(level, pos.set(x, y, z), COLLISION);
                        if (shape.isEmpty()) continue;
                        for (AABB box : shape.toAabbs()) if (box.move(x, y, z).intersects(envelope)) return false;
                    }
            }
        }
        return true;
    }

    boolean visible(ServerLevel level, Vec3 origin, Vec3 end) {
        Vec3 delta = end.subtract(origin);
        double distance = delta.length();
        if (distance > BEAM_RANGE || -delta.y < distance * MIN_DOWN || !mask.test(block)) return false;
        int minX = Mth.floor(Math.min(origin.x, end.x)) >> 4, maxX = Mth.floor(Math.max(origin.x, end.x)) >> 4;
        int minZ = Mth.floor(Math.min(origin.z, end.z)) >> 4, maxZ = Mth.floor(Math.max(origin.z, end.z)) >> 4;
        for (int cx = minX; cx <= maxX; cx++) for (int cz = minZ; cz <= maxZ; cz++)
            if (level.getChunkSource().getChunkNow(cx, cz) == null) return false;
        var hit = level.clip(new ClipContext(origin, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, COLLISION));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(block);
    }
}
