package com.iridium126.createmanaindustry.content.kinetics.amethystthruster;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.simibubi.create.AllBlockEntityTypes;
import com.simibubi.create.AllBlocks;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.block.propeller.BlockEntityPropeller;
import dev.ryanhcode.sable.api.physics.force.ForceGroups;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelSerializer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.CaveFeatures;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GeodeCrackSettings;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(CreateManaIndustry.MODID)
@PrefixGameTestTemplate(false)
public final class AmethystThrusterGameTests {
    private static final List<Block> CRYSTAL_STAGES = List.of(Blocks.SMALL_AMETHYST_BUD, Blocks.MEDIUM_AMETHYST_BUD,
            Blocks.LARGE_AMETHYST_BUD, Blocks.AMETHYST_CLUSTER);

    @GameTest(template = "amethyst_thruster_test")
    public static void optionalRegistrationAndMotherRockParity(GameTestHelper helper) {
        var id = CreateManaIndustry.modLoc("amethyst_thruster");
        boolean expected = Boolean.getBoolean("cmi.amethystThruster.expectSable");
        helper.assertTrue(BuiltInRegistries.BLOCK.containsKey(id) == expected, "Unexpected block registration");
        helper.assertTrue(BuiltInRegistries.ITEM.containsKey(id) == expected, "Unexpected item registration");
        helper.assertTrue(BuiltInRegistries.BLOCK_ENTITY_TYPE.containsKey(id) == expected, "Unexpected block entity registration");
        if (!expected) {
            helper.succeed();
            return;
        }

        var level = helper.getLevel();
        var pos = helper.absolutePos(BlockPos.ZERO).above(12);
        var thruster = BuiltInRegistries.BLOCK.get(id).defaultBlockState();
        var vanilla = Blocks.BUDDING_AMETHYST.defaultBlockState();
        helper.assertTrue(thruster.getDestroySpeed(level, pos) == vanilla.getDestroySpeed(level, pos)
                        && thruster.getBlock().getExplosionResistance() == vanilla.getBlock().getExplosionResistance()
                        && thruster.getSoundType(level, pos, null) == vanilla.getSoundType(level, pos, null)
                        && thruster.getPistonPushReaction() == vanilla.getPistonPushReaction()
                        && thruster.isCollisionShapeFullBlock(level, pos) && thruster.isRandomlyTicking()
                        && thruster.is(BlockTags.MINEABLE_WITH_PICKAXE) && thruster.is(BlockTags.CRYSTAL_SOUND_BLOCKS),
                "The thruster differs from budding amethyst");
        helper.assertTrue(Block.getDrops(thruster, level, pos, null, null, Items.DIAMOND_PICKAXE.getDefaultInstance()).isEmpty(),
                "Mining yielded a thruster");
        helper.assertTrue(thruster.rotate(Rotation.CLOCKWISE_90).getValue(AmethystThrusterBlock.FACING) == Direction.EAST
                        && thruster.mirror(Mirror.LEFT_RIGHT).getValue(AmethystThrusterBlock.FACING) == Direction.SOUTH,
                "Incorrect structure rotation or mirror");

        for (Direction facing : Direction.values()) {
            var state = thruster.setValue(AmethystThrusterBlock.FACING, facing);
            level.setBlockAndUpdate(pos, state);
            for (Direction side : Direction.values()) {
                var target = pos.relative(side);
                level.setBlockAndUpdate(target, Blocks.AIR.defaultBlockState());
                for (Block stage : CRYSTAL_STAGES) {
                    state.randomTick(level, pos, new ForcedDirectionRandom(side));
                    var grown = level.getBlockState(target);
                    helper.assertTrue(side == facing ? grown.isAir()
                                    : grown.is(stage) && grown.getValue(AmethystClusterBlock.FACING) == side,
                            "Wrong crystal growth at " + facing + " nozzle on side " + side);
                }
                level.setBlockAndUpdate(target, Blocks.AIR.defaultBlockState());
            }
        }
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        helper.succeed();
    }

    @GameTest(template = "amethyst_thruster_test")
    public static void overworldGeodePlacementKeepsVanillaCrackChance(GameTestHelper helper) {
        var level = helper.getLevel();
        var configured = level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE)
                .getOrThrow(CaveFeatures.AMETHYST_GEODE);
        var config = (GeodeConfiguration) configured.config();
        boolean expected = Boolean.getBoolean("cmi.amethystThruster.expectSable");
        var origin = new BlockPos(15, 16, 15);
        for (long seed : new long[] {3, 267, 1701}) {
            var region = new StoneGeodeRegion(level, origin);
            var repeat = new StoneGeodeRegion(level, origin);
            for (var workspace : List.of(region, repeat)) {
                helper.assertTrue(configured.place(workspace, level.getChunkSource().getGenerator(), RandomSource.create(seed), origin),
                        "Fixed-seed geode failed to generate");
            }
            var thrusters = region.writes.entrySet().stream()
                    .filter(entry -> entry.getValue().getBlock() instanceof AmethystThrusterBlock).toList();
            helper.assertTrue(region.writes.equals(repeat.writes), "Geode replay diverged at seed " + seed);
            helper.assertTrue(region.writes.keySet().stream().map(ChunkPos::asLong).distinct().count() > 1,
                    "The fixture must cross chunk edges");
            helper.assertTrue(thrusters.size() == (expected ? 1 : 0), "Wrong number of thrusters at seed " + seed);
            if (expected) {
                var thruster = thrusters.getFirst();
                var front = thruster.getKey().relative(thruster.getValue().getValue(AmethystThrusterBlock.FACING));
                helper.assertTrue(region.getBlockState(front).isAir(), "Geode nozzle is obstructed at " + front);
            }
        }
        var crack = config.geodeCrackSettings;
        var closed = new GeodeConfiguration(config.geodeBlockSettings, config.geodeLayerSettings,
                new GeodeCrackSettings(0, crack.baseCrackSize, crack.crackPointOffset), config.usePotentialPlacementsChance,
                config.useAlternateLayer0Chance, config.placementsRequireLayer0Alternate, config.outerWallDistance,
                config.distributionPoints, config.pointOffset, config.minGenOffset, config.maxGenOffset,
                config.noiseMultiplier, config.invalidBlocksThreshold);
        var sealed = new StoneGeodeRegion(level, origin);
        helper.assertTrue(Feature.GEODE.place(closed, sealed, level.getChunkSource().getGenerator(), RandomSource.create(3), origin),
                "Closed geode failed to generate");
        helper.assertTrue(sealed.writes.values().stream().noneMatch(state -> state.getBlock() instanceof AmethystThrusterBlock),
                "A closed geode generated a thruster");
        helper.succeed();
    }

    @GameTest(template = "amethyst_thruster_test")
    public static void geodeChoosesTheLongestLeverArmAndClearsItsOwnCrystal(GameTestHelper helper) {
        if (Boolean.getBoolean("cmi.amethystThruster.expectSable")) {
            var origin = BlockPos.ZERO.above(16);
            var far = origin.east(8);
            var region = new StoneGeodeRegion(helper.getLevel(), origin);
            var selection = new GeodeThrusterPlacement();
            record(selection, region, origin, Blocks.AMETHYST_BLOCK.defaultBlockState(), false);
            record(selection, region, far, Blocks.BUDDING_AMETHYST.defaultBlockState(), false);
            record(selection, region, origin.west(2), Blocks.CALCITE.defaultBlockState(), false);
            record(selection, region, origin.west(3), Blocks.SMOOTH_BASALT.defaultBlockState(), false);
            for (var front : List.of(origin.above(), far.above(), far.east())) {
                record(selection, region, front, Blocks.AIR.defaultBlockState(), true);
            }
            record(selection, region, far.above(), Blocks.SMALL_AMETHYST_BUD.defaultBlockState()
                    .setValue(AmethystClusterBlock.FACING, Direction.UP), false);
            selection.place(region);
            var result = region.getBlockState(far);
            helper.assertTrue(result.getBlock() instanceof AmethystThrusterBlock
                            && result.getValue(AmethystThrusterBlock.FACING) == Direction.UP,
                    "The tangential far-side candidate should produce the most torque");
            helper.assertTrue(region.getBlockState(far.above()).isAir(), "Attached nozzle crystal was not removed");
            helper.assertTrue(region.getBlockState(origin).is(Blocks.AMETHYST_BLOCK), "More than one block was replaced");
        }
        helper.succeed();
    }

    @GameTest(template = "amethyst_thruster_test")
    public static void sixWaySableForceAndReload(GameTestHelper helper) {
        if (Boolean.getBoolean("cmi.amethystThruster.expectSable")) SableChecks.forceAndReload(helper);
        helper.succeed();
    }

    private static void record(GeodeThrusterPlacement placement, StoneGeodeRegion region, BlockPos pos,
                               BlockState state, boolean crack) {
        placement.trackWrite(ignored -> true).test(region.getBlockState(pos));
        region.setBlock(pos, state, Block.UPDATE_CLIENTS);
        placement.record(region, pos, state, crack);
    }

    private static final class ForcedDirectionRandom extends LegacyRandomSource {
        private final Direction direction;

        ForcedDirectionRandom(Direction direction) {
            super(0);
            this.direction = direction;
        }

        @Override
        public int nextInt(int bound) {
            return bound == 6 ? direction.ordinal() : 0;
        }
    }

    private static final class StoneGeodeRegion extends WorldGenRegion {
        private final Map<BlockPos, BlockState> writes = new HashMap<>();

        StoneGeodeRegion(ServerLevel level, BlockPos origin) {
            super(level, null, ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES),
                    new ProtoChunk(new ChunkPos(origin), UpgradeData.EMPTY, level,
                            level.registryAccess().registryOrThrow(Registries.BIOME), null));
        }

        @Override public long getSeed() { return 4831; }
        @Override public BlockState getBlockState(BlockPos pos) { return writes.getOrDefault(pos, Blocks.STONE.defaultBlockState()); }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursion) {
            writes.put(pos.immutable(), state);
            return true;
        }
    }

    private static final class SableChecks {
        private static void forceAndReload(GameTestHelper helper) {
            var level = helper.getLevel();
            var anchor = helper.absolutePos(BlockPos.ZERO).above(40);
            var baseState = BuiltInRegistries.BLOCK.get(CreateManaIndustry.modLoc("amethyst_thruster")).defaultBlockState();
            var container = SubLevelContainer.getContainer(level);
            ServerSubLevel sub = null;
            try {
                level.setBlockAndUpdate(anchor, baseState);
                helper.assertTrue(level.getBlockEntity(anchor) instanceof AmethystThrusterBlockEntity stationary && !stationary.isActive(),
                        "An unassembled thruster must be inactive");
                int x = anchor.getX(), y = anchor.getY(), z = anchor.getZ();
                sub = SubLevelAssemblyHelper.assembleBlocks(level, anchor, List.of(anchor), new BoundingBox3i(x, y, z, x, y, z));
                var plotPos = sub.getPlot().getCenterBlock();
                for (Direction facing : Direction.values()) {
                    level.setBlockAndUpdate(plotPos, baseState.setValue(AmethystThrusterBlock.FACING, facing));
                    verifyForce(helper, sub, plotPos, facing);
                }
                var data = SubLevelSerializer.fromData(SubLevelSerializer.toData(sub, List.of()).fullTag().copy());
                container.removeSubLevel(sub, SubLevelRemovalReason.REMOVED);
                container.processSubLevelRemovals();
                sub = SubLevelSerializer.fullyLoad(level, data);
                helper.assertTrue(sub != null, "Sable could not reload the thruster plot");
                var reloadedPos = sub.getPlot().getCenterBlock();
                helper.assertTrue(level.getBlockState(reloadedPos).getValue(AmethystThrusterBlock.FACING) == Direction.EAST,
                        "The nozzle direction did not survive the plot reload");
                verifyForce(helper, sub, reloadedPos, Direction.EAST);
            } finally {
                if (sub != null && !sub.isRemoved()) container.removeSubLevel(sub, SubLevelRemovalReason.REMOVED);
                level.setBlockAndUpdate(anchor, Blocks.AIR.defaultBlockState());
            }
        }

        private static void verifyForce(GameTestHelper helper, ServerSubLevel sub, BlockPos pos, Direction facing) {
            var level = helper.getLevel();
            var thruster = (AmethystThrusterBlockEntity) level.getBlockEntity(pos);
            helper.assertTrue(sub.getPlot().getBlockEntityActors().iterator().next() == thruster,
                    "The assembled thruster is not a Sable actor");
            var fan = AllBlockEntityTypes.ENCASED_FAN.get().create(pos,
                    AllBlocks.ENCASED_FAN.getDefaultState().setValue(AmethystThrusterBlock.FACING, facing));
            fan.setSpeed(256.0f * facing.getAxisDirection().getStep());
            var reference = (BlockEntityPropeller) fan;
            helper.assertTrue(thruster.getThrust() == reference.getThrust() && thruster.getAirflow() == reference.getAirflow(),
                    "Thrust does not match the 256 RPM Sable fan on " + facing);

            var handle = RigidBodyHandle.of(sub);
            var forces = sub.getOrCreateQueuedForceGroup(ForceGroups.PROPULSION.get());
            forces.reset();
            thruster.sable$tick(sub);
            thruster.sable$physicsTick(sub, handle, 0.05);
            var force = forces.getForceTotal().getLocalForce();
            double opposite = force.dot(facing.getStepX(), facing.getStepY(), facing.getStepZ());
            helper.assertTrue(opposite < 0 && Math.abs(force.length() + opposite) < 1e-8,
                    "Wrong direction or no force for nozzle " + facing + ": " + force);

            var front = pos.relative(facing);
            level.setBlockAndUpdate(front, Blocks.STONE.defaultBlockState());
            forces.reset();
            thruster.sable$tick(sub);
            thruster.sable$physicsTick(sub, handle, 0.05);
            helper.assertTrue(!thruster.isActive() && forces.getForceTotal().getLocalForce().lengthSquared() == 0,
                    "An obstructed nozzle still applies force");
            level.setBlockAndUpdate(front, Blocks.AIR.defaultBlockState());
            thruster.sable$tick(sub);
        }
    }
}
