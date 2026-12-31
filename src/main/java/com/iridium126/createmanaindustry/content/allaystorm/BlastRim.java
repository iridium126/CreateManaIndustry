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
    private final List<BlockState> rubble;
    private final int reach, originX, originZ;
    private int openIndex, face;
    private final net.minecraft.world.phys.Vec3 incoming;
    private int column;
    private boolean lifting, done;

    BlastRim(ServerLevel level, BlastShape.GroundShape shape, Predicate<BlockPos> mask,
             BlastSections.Plan plan, List<BlockPos> openings, boolean decorate, List<BlockState> rubble, net.minecraft.world.phys.Vec3 incoming) {
        lifting = !decorate;
        this.level = level;
        this.shape = shape;
        this.mask = mask;
        this.plan = plan;
        this.openings = openings;
        this.rubble = rubble;
        this.originX = net.minecraft.util.Mth.floor(shape.point.x);
        this.originZ = net.minecraft.util.Mth.floor(shape.point.z);
        this.reach = (int) Math.ceil(shape.radius * 1.15);
        this.incoming = incoming;
    }

    boolean done() {
        return done;
    }

    boolean tick(BooleanSupplier timeLeft) {
        if (done) return true;
        if (!StormBlast.permitsTerrain(level)) return done = true;
        if (!lifting) {
            int checks = 0;
            while (openIndex < openings.size() && checks++ < OPENING_CHECKS && timeLeft.getAsBoolean()) {
                BlockPos opening = openings.get(openIndex);
                if (face == 0) {
                    if (!StormBlast.loaded(level, opening)) { openIndex++; continue; }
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
        if (rubble.isEmpty() || shape.wet) return done = true;
        int width = 2 * reach + 1, size = width * width;
        // The stride is coprime to width. Spread even a small rubble budget around the whole lip.
        while (!rubble.isEmpty() && column < size && checks++ < LIFT_COLUMNS && timeLeft.getAsBoolean()) {
            int index = (column++ * (2 * width + 1)) % size;
            int x = originX + index % width - reach, z = originZ + index / width - reach;
            if (ring(x, z)) lift(x, z);
        }
        done = rubble.isEmpty() || column >= size;
        return done;
    }

    private boolean ring(int x, int z) {
        double dx = x + .5 - shape.point.x;
        double dz = z + .5 - shape.point.z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        return distance >= shape.radius * .9 && distance <= shape.radius * 1.15;
    }

    private void lift(int x, int z) {
        if (!level.hasChunkAt(cursor.set(x, level.getMinBuildHeight(), z))) return;
        long hash = HashCommon.murmurHash3(shape.seed ^ BlockPos.asLong(x, 0, z));
        double pattern = shape.noise.getValue(x * .24, shape.point.y * .24, z * .24);
        double downrange = (incoming.x * (x - originX) + incoming.z * (z - originZ)) / shape.radius;
        if ((hash & 255) > 59 + pattern * 76 + downrange * 35) return;
        int top = Math.min(level.getMaxBuildHeight() - 1, (int) shape.point.y + 4);
        int bottom = Math.max(level.getMinBuildHeight(), (int) shape.point.y - 5);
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
        if (surface.hasBlockEntity() || surface.getDestroySpeed(level, cursor) < 0
                || plan.rejected(cursor) || !mask.test(cursor)) return;
        int lift = 1 + (int) Math.max(0, pattern * 3 + (hash >>> 60) / 16.);
        for (int i = 1; i <= lift && !rubble.isEmpty(); i++) {
            var pos = new BlockPos(x, surfaceY + i, z);
            if (!StormBlast.loaded(level, pos) || !mask.test(pos) || plan.rejected(pos)) break;
            var rock = rubble.getLast();
            if (!GeodeFragmentEntity.place(level, pos, rock, null)) break;
            rubble.removeLast();
        }
    }

    private void decorate(BlockPos opening, Direction direction) {
        BlockPos surface = opening.relative(direction);
        long key = surface.asLong();
        if (!seen.add(key) || plan.rejected(surface)) return;
        if (surface.distToCenterSqr(shape.point) > (shape.radius + 1) * (shape.radius + 1)) return;
        double exposure = shape.noise.getValue(surface.getX() * .22, surface.getY() * .22, surface.getZ() * .22);
        double heat = 1 - Math.min(1., surface.distToCenterSqr(shape.point) / (shape.radius * shape.radius));
        if (exposure + .34 * heat < .48 || !StormBlast.loaded(level, surface)) return;
        BlockState fragment = (exposure > .67 || heat > .32 ? Blocks.SMOOTH_BASALT : Blocks.CALCITE).defaultBlockState();
        var ground = level.getBlockState(surface);
        if (BlastCommit.craterGround(ground) && ground.getFluidState().isEmpty() && !ground.hasBlockEntity()
                && ground.getDestroySpeed(level, surface) >= 0 && ground.getBlock().getExplosionResistance() < BlastShape.RESISTANCE_CUTOFF
                && ground.isCollisionShapeFullBlock(level, surface)
                && mask.test(surface))
            level.setBlockAndUpdate(surface.immutable(), fragment);
    }
}
