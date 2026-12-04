package com.iridium126.createmanaindustry.content.kinetics.amethystthruster;

import com.iridium126.createmanaindustry.CMIBlocks;
import dev.ryanhcode.sable.mixinterface.block_properties.BlockStateExtension;
import dev.ryanhcode.sable.physics.config.block_properties.PhysicsBlockPropertyTypes;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Records a single cracked geode, whose shell can cross more than one chunk. */
public final class GeodeThrusterPlacement {
    private static final Direction[] DIRECTIONS = Direction.values();

    private final Block thruster;
    private final LongOpenHashSet shell = new LongOpenHashSet();
    private final LongOpenHashSet crack = new LongOpenHashSet();
    private final LongOpenHashSet crystals = new LongOpenHashSet();
    private final Predicate<BlockState> trackReplaceable = this::trackReplaceable;
    private Predicate<BlockState> replaceable;
    private boolean writeAllowed;

    public GeodeThrusterPlacement() {
        this.thruster = CMIBlocks.AMETHYST_THRUSTER.get();
    }

    public Predicate<BlockState> trackWrite(Predicate<BlockState> original) {
        replaceable = original;
        writeAllowed = false;
        return trackReplaceable;
    }

    private boolean trackReplaceable(BlockState state) {
        writeAllowed = replaceable.test(state);
        return writeAllowed;
    }

    public void record(WorldGenLevel level, BlockPos pos, BlockState placed, boolean crackCarve) {
        if (!writeAllowed || level.getBlockState(pos) != placed) return;
        if (crackCarve) {
            crack.add(pos.asLong());
        } else if (isInnerLayer(placed) || placed.is(Blocks.CALCITE) || placed.is(Blocks.SMOOTH_BASALT)) {
            shell.add(pos.asLong());
        } else if (placed.getBlock() instanceof AmethystClusterBlock) {
            crystals.add(pos.asLong());
        }
    }

    public void place(WorldGenLevel level) {
        if (crack.isEmpty() || shell.isEmpty()) return;
        FinalTerrain terrain = level instanceof FinalTerrain finalTerrain ? finalTerrain : pos -> null;
        double massSum = 0;
        double momentX = 0;
        double momentY = 0;
        double momentZ = 0;
        // Use Sable's public property lookup without linking its registry-provider type.
        var massProperty = PhysicsBlockPropertyTypes.getPropertyType(dev.ryanhcode.sable.Sable.sablePath("mass"));
        if(massProperty==null)return;
        var shellIterator = shell.iterator();
        while (shellIterator.hasNext()) {
            var pos = BlockPos.of(shellIterator.nextLong());
            var state = level.getBlockState(pos);
            if (terrain.geodeOverlay(pos) != null) continue;
            // The tracked materials are full cubes. Read their Sable mass without its shared shape cache.
            double mass = ((Number)((BlockStateExtension) state).sable$getProperty(massProperty)).doubleValue();
            massSum += mass;
            momentX += mass * pos.getX();
            momentY += mass * pos.getY();
            momentZ += mass * pos.getZ();
        }
        if (!(massSum > 0)) return;

        // Each shell block is a full cube. Its 0.5 center offset cancels out of the lever arm.
        double centerX = momentX / massSum;
        double centerY = momentY / massSum;
        double centerZ = momentZ / massSum;
        Candidate best = null;
        var airIterator = crack.iterator();
        while (airIterator.hasNext()) {
            var front = BlockPos.of(airIterator.nextLong());
            var overlay = terrain.geodeOverlay(front);
            var frontState = overlay != null ? overlay : level.getBlockState(front);
            boolean removeCrystal = overlay == null && crystals.contains(front.asLong())
                    && frontState.getBlock() instanceof AmethystClusterBlock;
            if (!frontState.isAir() && !removeCrystal) continue;

            for (Direction facing : DIRECTIONS) {
                if (removeCrystal && frontState.getValue(AmethystClusterBlock.FACING) != facing) continue;
                var pos = front.relative(facing.getOpposite());
                if (!shell.contains(pos.asLong()) || terrain.geodeOverlay(pos) != null
                        || !isInnerLayer(level.getBlockState(pos))) continue;

                double torque = torqueSquared(pos, facing, centerX, centerY, centerZ);
                if (best == null || best.losesTo(pos, facing, torque)) {
                    best = new Candidate(pos, facing, torque, removeCrystal);
                }
            }
        }
        if (best == null) return;

        var state = thruster.defaultBlockState().setValue(AmethystThrusterBlock.FACING, best.facing());
        if (level.setBlock(best.pos(), state, Block.UPDATE_CLIENTS) && best.removeCrystal()) {
            level.setBlock(best.pos().relative(best.facing()), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private static boolean isInnerLayer(BlockState state) {
        return state.is(Blocks.AMETHYST_BLOCK) || state.is(Blocks.BUDDING_AMETHYST);
    }

    // For fixed thrust along a block axis, comparing squared perpendicular distances is equivalent to comparing torque.
    static double torqueSquared(BlockPos pos, Direction facing, double centerX, double centerY, double centerZ) {
        double x = pos.getX() - centerX;
        double y = pos.getY() - centerY;
        double z = pos.getZ() - centerZ;
        return switch (facing.getAxis()) {
            case X -> y * y + z * z;
            case Y -> x * x + z * z;
            case Z -> x * x + y * y;
        };
    }

    private record Candidate(BlockPos pos, Direction facing, double torque, boolean removeCrystal) {
        boolean losesTo(BlockPos otherPos, Direction otherFacing, double otherTorque) {
            int scoreOrder = Double.compare(otherTorque, torque);
            if (scoreOrder != 0) return scoreOrder > 0;
            int posOrder = otherPos.compareTo(pos);
            return posOrder < 0 || posOrder == 0 && otherFacing.get3DDataValue() < facing.get3DDataValue();
        }
    }

    public interface FinalTerrain {
        /** A later structure write at this position, or null if the geode write will be kept. */
        @Nullable BlockState geodeOverlay(BlockPos pos);
    }
}
