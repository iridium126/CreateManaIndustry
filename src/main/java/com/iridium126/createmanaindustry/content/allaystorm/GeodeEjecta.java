package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Impact-time sampling. No reference to the retired sublevel survives in a flying fragment. */
record GeodeEjecta(GeodeImpactProfile profile, UUID body, Vec3 point, Vec3 center, Vec3 incoming,
                   Vec3 spin, UnaryOperator<Vec3> world, long seed) {
    private static final Direction[] SIDES = Direction.values();

    /** Filled during the existing Sable plot scan, before any body edits or explosion events. */
    static final class Measure {
        private final int[] xs, ys, zs;
        private final int x, y, z;
        private int count;
        Measure(int x, int y, int z, int sx, int sy, int sz) {
            this.x = x;
            this.y = y;
            this.z = z;
            xs = new int[Math.clamp(sx, 1, 1024)];
            ys = new int[Math.clamp(sy, 1, 1024)];
            zs = new int[Math.clamp(sz, 1, 1024)];
        }

        void include(BlockPos p) {
            xs[Math.clamp(p.getX() - x, 0, xs.length - 1)]++;
            ys[Math.clamp(p.getY() - y, 0, ys.length - 1)]++;
            zs[Math.clamp(p.getZ() - z, 0, zs.length - 1)]++;
            count++;
        }

        GeodeImpactProfile profile(ServerLevel level, Vec3 scale, Vec3 point, float power) {
            float r = GeodeImpactProfile.visualRadius(xs, ys, zs, count, scale);
            return GeodeImpactProfile.of(r, power, water(level, point), ServerConfig.stormGeodeCraterRadius);
        }
    }

    private static boolean water(ServerLevel level, Vec3 point) {
        BlockPos p = BlockPos.containing(point);
        for (int dy = -1; dy <= 3; dy++) {
            var at = p.above(dy);
            if (!StormBlast.loaded(level, at)) continue;
            var fluid = level.getFluidState(at);
            if (fluid.is(FluidTags.WATER) && (dy >= 0 || at.getY() + fluid.getHeight(level, at) >= point.y - .05))
                return true;
        }
        return false;
    }

    static boolean eligible(BlockState state) {
        return state.is(Blocks.AMETHYST_BLOCK) || state.is(Blocks.CALCITE) || state.is(Blocks.SMOOTH_BASALT);
    }

    private static boolean exposed(ServerLevel level, BlockPos p) {
        for (Direction side : SIDES) {
            var q = p.relative(side);
            if (!StormBlast.loaded(level, q)) return true;
            var neighbour = level.getBlockState(q);
            if (neighbour.isAir() || neighbour.liquid()) return true;
        }
        return false;
    }

    record Launch(BlockPos cell, BlockState state, Vec3 position, Vec3 velocity, int delay) {}

    /** A bounded partial shuffle of event-approved, fast-path cells. Put selected cells first
     * so they can be debited only on successful removal within the synchronous cleanup budget. */
    Launch[] select(ServerLevel level, List<BlockPos> cells, int budget) {
        int cap = Math.min(Math.min(budget, cells.size()), Math.min(profile.fragmentCount(),
                GeodeFragmentEntity.available(level)));
        if (cap <= 0) return new Launch[0];
        var result = new Launch[cap];
        var random = RandomSource.create(seed);
        var normal = center.subtract(point).normalize();
        if (normal.lengthSqr() < .5) normal = new Vec3(0, 1, 0);
        int selected = 0;
        for (int i = 0; i < Math.min(cells.size(), cap * 48) && selected < cap; i++) {
            Collections.swap(cells, i, i + random.nextInt(cells.size() - i));
            BlockPos p = cells.get(i);
            BlockState state = level.getBlockState(p);
            if (!eligible(state) || !exposed(level, p)) continue;
            Vec3 origin = world.apply(Vec3.atCenterOf(p));
            Vec3 arm = origin.subtract(center);
            Vec3 direction = arm.normalize().add(normal.scale(.42)).add(
                    random.nextDouble() - .5, .35 + random.nextDouble() * .45, random.nextDouble() - .5);
            double inward = direction.dot(normal);
            if (inward < .15) direction = direction.add(normal.scale(.15 - inward));
            double speed = 10 + random.nextDouble() * 18;
            Vec3 v = direction.normalize().scale(speed).add(incoming.scale(.15)).add(spin.cross(arm).scale(.46));
            v = v.add(0, Math.max(0, 4 - v.y), 0);
            v = v.scale(Math.min(1, 36 / v.length()) * (profile.wet() ? .55 : 1));
            result[selected] = new Launch(p, state, origin, v, 2 + random.nextInt(8));
            Collections.swap(cells, i, selected++);
        }
        return result;
    }
}
