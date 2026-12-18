package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Crater lip decoration: deterministic shell fragments on exposed surfaces plus a lifted ring of
 * rubble just outside the crater. Runs after water refill so the lip is not drowned.
 */
final class BlastRim {
    static final int OPENING_CHECKS = 16_384;
    static final int LIFT_COLUMNS = 1_024;
    private static final Direction[] FACES = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
    };

    private final ServerLevel level;
    private final BlastShape.GroundShape shape;
    private final Predicate<BlockPos> mask;
    private final BlastSections.Plan plan;
    private final List<BlockPos> openings;
    private final LongOpenHashSet seen = new LongOpenHashSet();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final int reach;
    private int openIndex, face;
    private int liftX, liftZ;
    private boolean lifting, done;

    BlastRim(ServerLevel level, BlastShape.GroundShape shape, Predicate<BlockPos> mask,
             BlastSections.Plan plan, List<BlockPos> openings, boolean decorate) {
        lifting = !decorate;
        this.level = level;
        this.shape = shape;
        this.mask = mask;
        this.plan = plan;
        this.openings = openings;
        this.reach = (int) Math.ceil(shape.radius * 1.15);
        this.liftX = -reach;
        this.liftZ = -reach;
    }

    boolean done() {
        return done;
    }

    boolean tick(BooleanSupplier timeLeft) {
        if (done) return true;
        if (!lifting) {
            int checks = 0;
            while (openIndex < openings.size() && checks++ < OPENING_CHECKS && timeLeft.getAsBoolean()) {
                BlockPos opening = openings.get(openIndex);
                if (face == 0) {
                    var state = level.getBlockState(opening);
                    if (!state.isAir() && !BlastWater.isWater(state)) {
                        openIndex++;
                        continue;
                    }
                }
                decorate(opening, FACES[face++]);
                if (face >= FACES.length) {
                    face = 0;
                    openIndex++;
                }
            }
            if (openIndex < openings.size()) return false;
            lifting = true;
        }
        int checks = 0;
        while (checks++ < LIFT_COLUMNS && timeLeft.getAsBoolean() && !advanceColumn()) {
            if (!ring(liftX, liftZ)) continue;
            lift(liftX, liftZ);
        }
        if (liftX > reach) done = true;
        return done;
    }

    /** Advances the column cursor; returns true once the ring has been exhausted. */
    private boolean advanceColumn() {
        if (++liftZ > reach) {
            liftZ = -reach;
            if (++liftX > reach) return true;
        }
        return false;
    }

    private boolean ring(int x, int z) {
        double dx = x + .5 - shape.point.x;
        double dz = z + .5 - shape.point.z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        return distance >= shape.radius * .9 && distance <= shape.radius * 1.15;
    }

    private void lift(int x, int z) {
        int top = Math.min(level.getMaxBuildHeight() - 1, shape.shapeMaxY() + 4);
        int bottom = Math.max(level.getMinBuildHeight(), shape.shapeMinY());
        int surfaceY = Integer.MIN_VALUE;
        BlockState surface = null;
        for (int y = top; y >= bottom; y--) {
            cursor.set(x, y, z);
            var state = level.getBlockState(cursor);
            if (state.isAir() || state.liquid() || state.getCollisionShape(level, cursor).isEmpty()) continue;
            surfaceY = y;
            surface = state;
            break;
        }
        if (surface == null || !BlastCommit.craterGround(surface) || !surface.getFluidState().isEmpty()) return;
        long hash = HashCommon.murmurHash3(shape.seed ^ BlockPos.asLong(x, 0, z));
        int lift = 1 + (int) ((hash >>> 32) % 4);
        var material = rimMaterial(hash);
        for (int i = 1; i <= lift; i++) {
            var pos = new BlockPos(x, surfaceY + i, z);
            if (!StormBlast.loaded(level, pos) || !mask.test(pos) || plan.rejected(pos)) break;
            if (!level.getBlockState(pos).isAir()) break;
            level.setBlockAndUpdate(pos, material);
        }
    }

    private static BlockState rimMaterial(long hash) {
        int pick = (int) ((hash >>> 24) % 10);
        return (pick < 5 ? Blocks.TUFF : pick < 8 ? Blocks.BASALT : Blocks.GRAVEL).defaultBlockState();
    }

    private void decorate(BlockPos opening, Direction direction) {
        BlockPos surface = opening.relative(direction);
        long key = surface.asLong();
        if (!seen.add(key) || plan.rejected(surface)) return;
        BlockState fragment = StormBlast.craterFragment(surface, shape.point, shape.power, shape.seed);
        if (fragment == null || !StormBlast.loaded(level, surface)) return;
        var ground = level.getBlockState(surface);
        if (BlastCommit.craterGround(ground) && ground.getFluidState().isEmpty() && !ground.hasBlockEntity()
                && ground.getDestroySpeed(level, surface) >= 0 && ground.isCollisionShapeFullBlock(level, surface)
                && mask.test(surface))
            level.setBlockAndUpdate(surface.immutable(), fragment);
    }
}
