package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/** One launch attempt's prediction against the loaded static world. Sable owns actual contacts. */
final class StormGeodeBallistics {
    private static final Direction.Axis[] AXES = Direction.Axis.values();
    private static final double EPSILON = 1e-7;
    private final ServerLevel level;
    private final StormRingNavigation.Terrain terrain;
    private final Vec3 origin, feet;
    private final AABB bounds;
    private final double lifetime;
    private final CollisionContext collision = CollisionContext.empty();
    private final Long2ObjectOpenHashMap<LevelChunk> chunks = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<List<AABB>> shapes = new Long2ObjectOpenHashMap<>();
    private final BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();

    StormGeodeBallistics(ServerLevel level, Vec3 origin, AABB bounds, Vec3 feet, double lifetime) {
        this.level = level;
        this.terrain = new StormRingNavigation.Terrain(level);
        this.origin = origin;
        this.bounds = bounds;
        this.feet = feet;
        this.lifetime = lifetime;
    }

    static StormGeodeMotion.Shot select(Vec3 from, Vec3 aim, Vec3 feet, Vec3 gravity, double drag,
                                      double step, Function<StormGeodeMotion.Shot, Vec3> contact) {
        StormGeodeMotion.Shot best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        // Shortest nominal flight first, so exact score ties keep the shorter shot.
        for (int candidate = 0; candidate < 11; candidate++) {
            var shot = StormGeodeMotion.solve(from, aim, gravity, drag, step, 2 + .75 * candidate, 72);
            if (shot == null) continue;
            Vec3 point = contact.apply(shot);
            if (point == null) continue;
            double distance = point.distanceToSqr(feet);
            if (distance < bestDistance) {
                best = shot;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static final class Crater {
        private static StormBlastCoverage field;
        private static int limit;
        static StormBlastCoverage field() {
            int configured = com.iridium126.createmanaindustry.infrastructure.config.ServerConfig.stormGeodeCraterRadius;
            if (field == null || limit != configured) {
                limit = configured;
                field = StormBlastCoverage.ground(StormGeodeSeed.power(StormSphere.CELLS.size()));
            }
            return field;
        }
    }

    // Same eleven-sweep budget as a player shot. Probe the face and flanks as well as the summit.
    StormGeodeMotion.Shot carve(Vec3 core, Vec3 gravity, double drag, double step) {
        var forward = new Vec3(feet.x-core.x,0,feet.z-core.z).normalize();
        var side = new Vec3(-forward.z,0,forward.x);
        var summit = feet.add(0,4.75,0);
        var face = feet.add(0, Math.max(-16, (core.y - feet.y) * .5), 0);
        var seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        var coverage = Crater.field();
        StormBlastCoverage.Material material = p -> StormBlastCoverage.resistance(terrain,p);
        StormGeodeMotion.Shot best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 11; i++) {
            Vec3 aim = switch (i % 4) {
                case 1 -> face;
                case 2 -> face.add(side.scale(6));
                case 3 -> face.add(side.scale(-6));
                default -> summit;
            };
            var shot = StormGeodeMotion.solve(origin,aim,gravity,drag,step,2 + .75*i,72);
            if (shot == null) continue;
            Vec3 hit = firstContact(shot);
            if (hit == null) continue;
            BlockPos at = BlockPos.containing(hit);
            if (!seen.add(at.asLong())) continue;
            double lateral = hit.subtract(feet).dot(side);
            if (Math.abs(lateral) > 22 || hit.y < core.y - 21 || hit.distanceToSqr(feet) > 48 * 48) continue;
            int gain = coverage.score(at,material,core.y - 8);
            if (gain == 0) continue;
            // Prefer clearing the obstructed corridor over unrelated dense terrain.
            double score = gain / (1 + lateral*lateral / 100 + hit.distanceToSqr(feet) / 1600);
            if (score > bestScore) {
                best = shot;
                bestScore = score;
            }
        }
        return best;
    }

    Vec3 firstContact(StormGeodeMotion.Shot shot) {
        Vec3 previous = origin;
        int steps = Mth.floor(lifetime / shot.step());
        int stride = Math.max(1, Mth.floor(.05 / shot.step()));
        for (int first = 0; first < steps;) {
            int last = Math.min(first + stride, steps);
            Vec3 next = origin.add(shot.displacementAt(last));
            Vec3 hit = sweep(bounds.move(previous.subtract(origin)), next.subtract(previous));
            if (hit != null) return hit;
            previous = next;
            first = last;
        }
        return null;
    }

    private Vec3 sweep(AABB from, Vec3 delta) {
        AABB swept = from.expandTowards(delta);
        int minX = Mth.floor(swept.minX - EPSILON), maxX = Mth.floor(swept.maxX + EPSILON);
        int minZ = Mth.floor(swept.minZ - EPSILON), maxZ = Mth.floor(swept.maxZ + EPSILON);
        // Some collision shapes, including fences, extend above their source block.
        int minY = Math.max(level.getMinBuildHeight(), Mth.floor(swept.minY - EPSILON) - 1);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, Mth.floor(swept.maxY + EPSILON));
        if (minY > maxY) return null;
        double earliest = Double.POSITIVE_INFINITY;
        Vec3 best = null;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
            LevelChunk chunk = chunk(cx, cz);
            if (chunk == null) continue;
            for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
                var section = chunk.getSection(chunk.getSectionIndex(sy << 4));
                if (section.hasOnlyAir()) continue;
                for (int y = Math.max(minY, sy << 4); y <= Math.min(maxY, (sy << 4) + 15); y++)
                    for (int z = Math.max(minZ, cz << 4); z <= Math.min(maxZ, (cz << 4) + 15); z++)
                        for (int x = Math.max(minX, cx << 4); x <= Math.min(maxX, (cx << 4) + 15); x++) {
                            var state = section.getBlockState(x & 15, y & 15, z & 15);
                            if (state.isAir()) continue;
                            block.set(x, y, z);
                            var parts = shapes.computeIfAbsent(block.asLong(),
                                    unused -> state.getCollisionShape(terrain, block, collision).toAabbs());
                            for (AABB part : parts) {
                                var solid = part.move(x, y, z);
                                double time = contactTime(from, delta, solid);
                                if (!Double.isFinite(time) || time > earliest) continue;
                                var point = contactPoint(from.move(delta.scale(time)), solid, feet);
                                if (time < earliest || point.distanceToSqr(feet) < best.distanceToSqr(feet)) {
                                    earliest = time;
                                    best = point;
                                }
                            }
                        }
            }
        }
        return best;
    }

    private LevelChunk chunk(int x, int z) {
        long key = ChunkPos.asLong(x, z);
        if (chunks.containsKey(key)) return chunks.get(key);
        LevelChunk chunk = StormGeodeSable.inPlot(level, block.set(x << 4, level.getMinBuildHeight(), z << 4))
                ? null : level.getChunkSource().getChunkNow(x, z);
        chunks.put(key, chunk);
        return chunk;
    }

    static double contactTime(AABB from, Vec3 delta, AABB solid) {
        double enter = Double.NEGATIVE_INFINITY;
        double exit = Double.POSITIVE_INFINITY;
        for (var axis : AXES) {
            double speed = delta.get(axis);
            double low = solid.min(axis) - from.max(axis);
            double high = solid.max(axis) - from.min(axis);
            if (speed == 0) {
                if (low > 0 || high < 0) return Double.NaN;
            } else {
                double a = low / speed;
                double b = high / speed;
                enter = Math.max(enter, Math.min(a, b));
                exit = Math.min(exit, Math.max(a, b));
            }
        }
        return enter <= exit && enter <= 1 && exit > 0 ? Math.max(0, enter) : Double.NaN;
    }

    private static Vec3 contactPoint(AABB at, AABB solid, Vec3 feet) {
        return new Vec3(Mth.clamp(Mth.clamp(feet.x, at.minX, at.maxX), solid.minX, solid.maxX),
                Mth.clamp(Mth.clamp(feet.y, at.minY, at.maxY), solid.minY, solid.maxY),
                Mth.clamp(Mth.clamp(feet.z, at.minZ, at.maxZ), solid.minZ, solid.maxZ));
    }
}
