package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import static com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry.BEAM_RANGE;

record StormRingDrill(int shaft, BlockPos block, Vec3 mouth, double radius, BooleanSupplier valid,
                      Predicate<BlockPos> mask, Consumer<StormBlast.Result> completion, StormDrillOrder order,
                      LongSet cargo) {
    boolean projected() { return !cargo.isEmpty(); }
    int capacity() {
        return projected() ? StormRingGeometry.EXCAVATION_PER_CHAMBER : StormRingGeometry.EXCAVATION_PER_GEODE;
    }

    StormRingDrill(int shaft, BlockPos block, Vec3 mouth, double radius, BooleanSupplier valid,
                   Predicate<BlockPos> mask, Consumer<StormBlast.Result> completion, StormDrillOrder order) {
        this(shaft, block, mouth, radius, valid, mask, completion, order, LongSet.of());
    }

    StormRingDrill(int shaft, BlockPos block, Vec3 mouth, double radius, BooleanSupplier valid,
                   Predicate<BlockPos> mask, Consumer<StormBlast.Result> completion) {
        this(shaft, block, mouth, radius, valid, mask, completion, null);
    }

    int priority() { return order == null ? 0 : order.priority(block); }
    void dispatched() { if (order != null) order.dispatched(block); }

    // Ring radius plus a member's dimensions and the client readiness tolerance.
    private static final double SIDE = StormRingNavigation.SIDE;
    private static final double MIN_DOWN = Math.sqrt(3) * .5;
    static final double STATION_GAP_SQUARED = 36;
    private static final double[] STOP_DISTANCES = {44, 40, 36, 32, 28, 24, 20, 16, 12, 8};
    private static final Vec3[] STATION_DIRECTIONS = stationDirections(15, 30);
    private static final Vec3[] PROJECTION_DIRECTIONS = stationDirections(4, 8, 15, 30);

    record Approach(Vec3 target, Vec3 stop, double standOff) {}

    Vec3 target(ServerLevel level) {
        var chunk = level.getChunkSource().getChunkNow(block.getX() >> 4, block.getZ() >> 4);
        if (chunk == null || !valid.getAsBoolean() || !mask.test(block)) return null;
        var shape = chunk.getBlockState(block).getCollisionShape(level, block, CollisionContext.empty());
        if (shape.isEmpty()) return null;
        // Aim inside an occupied part of slabs, stairs and other multipart shapes.
        var solid = shape.toAabbs().stream().max(Comparator.comparingDouble(
                box -> box.getXsize() * box.getYsize() * box.getZsize())).orElseThrow();
        return solid.getCenter().add(block.getX(), block.getY(), block.getZ());
    }

    List<Approach> stations(Vec3 target) {
        var stations = new ArrayList<Approach>(170);
        Vec3 entrance = entry();
        for (double distance : STOP_DISTANCES) for (Vec3 direction : projected() ? PROJECTION_DIRECTIONS : STATION_DIRECTIONS) {
            Vec3 stop = target.add(direction.x * distance, direction.y * distance, direction.z * distance);
            if (insideShaft(entrance, stop)) stations.add(new Approach(target, stop, distance));
        }
        stations.sort(Comparator.<Approach>comparingDouble(a -> a.stop.y < mouth.y ? 1 : 0)
                .thenComparingDouble(a -> a.standOff >= 36 ? 0 : 1)
                .thenComparingDouble(a -> -a.standOff)
                .thenComparingDouble(a -> lateralSquared(a.stop)));
        return List.copyOf(stations);
    }

    private static Vec3[] stationDirections(int... angles) {
        var directions = new Vec3[angles.length * 8 + 1];
        directions[0] = new Vec3(0, 1, 0);
        int index = 1;
        for (int degrees : angles) {
            double tilt = Math.toRadians(degrees), horizontal = Math.sin(tilt), vertical = Math.cos(tilt);
            for (int i = 0; i < 8; i++) {
                double angle = i * (Math.PI / 4);
                directions[index++] = new Vec3(Math.cos(angle) * horizontal, vertical, Math.sin(angle) * horizontal);
            }
        }
        return directions;
    }

    Vec3 entry() { return mouth.add(0, StormRingNavigation.BELOW + 1, 0); }

    boolean insideClearedColumn(Vec3 stop) {
        double extent = radius - SIDE;
        return extent >= 0 && lateralSquared(stop) <= extent * extent;
    }

    boolean insideShaft(Vec3 from, Vec3 to) {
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
        return insideShaft(from, to) && StormRingNavigation.clear(new StormRingNavigation.Terrain(level), from, to);
    }

    boolean visible(ServerLevel level, Vec3 origin, Vec3 end) {
        return mask.test(block) && visible(new StormRingNavigation.Terrain(level), origin, end);
    }

    boolean visible(StormRingNavigation.Terrain terrain, Vec3 origin, Vec3 end) {
        Vec3 delta = end.subtract(origin);
        double distance = delta.length();
        if (distance > BEAM_RANGE || -delta.y + 1e-6 < distance * MIN_DOWN) return false;
        var hit = StormRingNavigation.hit(terrain, origin, end, cargo);
        // A beam can reach a thin rib behind a ledge within its existing blast
        // radius. Only the masked stone can be approved for excavation.
        return hit.getType() == HitResult.Type.BLOCK && (hit.getBlockPos().equals(block)
                || projected() && hit.getBlockPos().distSqr(block) <= 9);
    }
}
