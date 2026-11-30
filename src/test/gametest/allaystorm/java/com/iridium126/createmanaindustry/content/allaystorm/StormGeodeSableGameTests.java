package com.iridium126.createmanaindustry.content.allaystorm;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelSerializer;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormGeodeSableGameTests {
    @GameTest(template = "storm_combat_test", timeoutTicks = 40)
    public static void fixedSeedReplaysNaturalGeodeShell(GameTestHelper helper) {
        var level = helper.getLevel();
        var feature = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE)
                .getHolderOrThrow(net.minecraft.data.worldgen.placement.CavePlacements.AMETHYST_GEODE).value();
        var config = (net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration)
                feature.feature().value().config();
        var seed = new StormGeodeSeed(314159, -64, 320, 6, 17, feature, config);
        StormGeodeSeed.Candidate first = null;
        net.minecraft.world.level.ChunkPos origin = null;
        for (int x = -8; x < 8 && first == null; x++) for (int z = -8; z < 8 && first == null; z++) {
            origin = new net.minecraft.world.level.ChunkPos(x, z);
            first = seed.candidate(origin);
        }
        if (first == null) throw new IllegalStateException("Expected a deterministic vanilla geode candidate");
        var replay = seed.candidate(origin);
        helper.assertTrue(first.origin().equals(replay.origin()) && first.shape().equals(replay.shape()),
                "A fixed feature seed should produce the same shell");
        helper.assertTrue(!first.interior().isEmpty() && first.interior().equals(replay.interior())
                        && first.interior().longStream().noneMatch(first.shape()::containsKey),
                "The seed should reproduce the original interior separately from the shell");
        helper.assertTrue(StormGeodeSeed.complete(first.counts(), replay.counts()), "Every natural shell layer must exist");
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 120)
    public static void geodeSableImpulseReachesLockedTargetAndReportsWorldContact(GameTestHelper helper) {
        if (!ModList.get().isLoaded("sable")) {
            helper.assertFalse(new StormGeodeAttack(helper.getLevel()).available(),
                    "The geode attack must be unavailable without Sable");
            helper.succeed();
            return;
        }
        runSable(helper);
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 360)
    public static void unobservedDrillingAndLiftPreserveTheNaturalShell(GameTestHelper helper) {
        if (!ModList.get().isLoaded("sable")) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(3, 5, 3)).atY(235);
        BlockPos overhead = pos.above(3);
        BlockPos cargo = pos.east().south(), mouth = cargo.east(), crack = cargo.below(), outside = crack.east(2);
        BlockPos cavity = mouth.below(2);
        level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(pos.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(pos.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        level.setBlock(overhead, Blocks.WHITE_WOOL.defaultBlockState(), 3);
        level.setBlock(cargo, Blocks.CHEST.defaultBlockState(), 3);
        level.setBlock(mouth, Blocks.OAK_PLANKS.defaultBlockState(), 3);
        level.setBlock(crack, Blocks.COBBLESTONE.defaultBlockState(), 3);
        level.setBlock(outside, Blocks.BRICKS.defaultBlockState(), 3);
        ((ChestBlockEntity) level.getBlockEntity(cargo)).setItem(3, new ItemStack(Items.DIAMOND, 7));
        Vec3 center = Vec3.atCenterOf(pos);
        long start = level.getGameTime();
        var storm = AllayStormData.create(pos, 4096, start, 17);
        var rings = new StormRings();
        var geodes = new StormGeodeAttack(level);
        var slots = new java.util.BitSet();
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        var bodyIds = new java.util.ArrayList<java.util.UUID>();
        var prepared = new java.util.concurrent.atomic.AtomicBoolean();
        var candidate = candidate(pos, LongSet.of(cargo.asLong(), mouth.asLong(), cavity.asLong()));
        helper.assertTrue(geodes.admit(candidate, ids.incrementAndGet(), start), "Could not reserve the synthetic geode");
        java.util.function.Consumer<StormGeodePackets.Frame> frames = frame -> {
            if (frame.phase() == StormGeodePackets.GATHER) {
                helper.assertTrue(level.isEmptyBlock(overhead), "Crew assembled before a logical ring cleared the shaft");
                helper.assertTrue(level.getBlockState(pos).is(Blocks.SMOOTH_BASALT)
                        && level.getBlockState(pos.east()).is(Blocks.CALCITE)
                        && level.getBlockState(pos.south()).is(Blocks.AMETHYST_BLOCK), "Excavation damaged the geode");
                prepared.set(true);
                helper.assertTrue(frame.seats().size() == 4, "Only the four exposed neighboring air blocks may have seats");
                level.setBlock(cavity.east(), Blocks.WATER.defaultBlockState(), 2);
            }
            if (frame.phase() == StormGeodePackets.LIFT) bodyIds.add(frame.body());
        };
        helper.succeedWhen(() -> {
            long now = level.getGameTime();
            Vec3 stormCenter = center.add(0, 54, 0);
            geodes.tick(storm, stormCenter, List.of(), false, slots, (m, point, margin) -> {},
                    rings, ids::incrementAndGet, frames);
            rings.tick(level, storm, stormCenter, List.of(), List.of(), slots, (m, point, margin) -> {},
                    StormNearbyRoster.lazy(storm, stormCenter, now + 4, slots), ids::incrementAndGet, packet -> {
                        helper.assertTrue(packet.frames().isEmpty(), "A logical ring created a visual frame");
                    }, packet -> {});
            helper.assertTrue(prepared.get() && !bodyIds.isEmpty(), "The geode has not assembled");
            var body = StormGeodeSable.find(level, bodyIds.getFirst());
            helper.assertTrue(body != null && body.position().y > pos.getY() + 1.5, "The assembled shell has not lifted");
            helper.assertTrue(level.getFluidState(cavity).isSource(), "Assembly did not refill the original interior air cell");
            helper.assertTrue(level.isEmptyBlock(cargo) && level.isEmptyBlock(mouth)
                            && level.getBlockState(crack).is(Blocks.COBBLESTONE)
                            && level.getBlockState(outside).is(Blocks.BRICKS),
                    "Cargo was left behind or the assembly crossed its footprint");
            var chestPos = body.plotAnchor().offset(cargo.subtract(pos));
            helper.assertTrue(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest
                            && chest.getItem(3).is(Items.DIAMOND) && chest.getItem(3).getCount() == 7,
                    "The Sable plot lost the moved container or its inventory");
            storm.active = false;
            geodes.tick(storm, stormCenter, List.of(), false, slots, (m, point, margin) -> {},
                    rings, ids::incrementAndGet, frames);
            checkReloadedPlot(helper, body, body.plotAnchor().offset(mouth.subtract(pos)), chestPos);
        });
    }

    private static void checkReloadedPlot(GameTestHelper helper, StormGeodeSable.Body body,
                                           BlockPos removed, BlockPos chest) {
        var level = helper.getLevel();
        var added = body.plotAnchor().above();
        level.setBlock(removed, Blocks.AIR.defaultBlockState(), 3);
        level.setBlock(added, Blocks.GOLD_BLOCK.defaultBlockState(), 3);
        var container = SubLevelContainer.getContainer(level);
        var sub = (ServerSubLevel) container.getSubLevel(body.id());
        var saved = SubLevelSerializer.fromData(SubLevelSerializer.toData(sub, List.of()).fullTag().copy());
        body.remove();
        container.processSubLevelRemovals();
        var reloaded = SubLevelSerializer.fullyLoad(level, saved);
        helper.assertTrue(reloaded != null, "Sable could not reload the saved geode");
        var newBody = StormGeodeSable.find(level, reloaded.getUniqueId());
        var current = newBody.blocks();
        helper.assertTrue(current.contains(chest) && current.contains(added) && !current.contains(removed),
                "The reloaded plot inventory ignored block changes");
        newBody.remove();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 160)
    public static void editedSeatsRequireFreshQuarterCrewReadiness(GameTestHelper helper) {
        if (!ModList.get().isLoaded("sable")) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(3, 4, 3)).atY(251);
        var added = pos.north();
        level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(pos.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(pos.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        var center = Vec3.atCenterOf(pos).add(0, 30, 0);
        var storm = AllayStormData.create(pos, 4096, level.getGameTime(), 36);
        var rings = new StormRings();
        var geodes = new StormGeodeAttack(level);
        var ids = new AtomicInteger();
        var slots = new BitSet();
        var gatherings = new ArrayList<StormGeodePackets.Frame>();
        var lifts = new ArrayList<StormGeodePackets.Frame>();
        helper.assertTrue(geodes.admit(candidate(pos, LongSet.of(added.asLong())), ids.incrementAndGet(),
                level.getGameTime()), "Could not reserve test geode");
        long[] changed = {-1, -1};
        helper.succeedWhen(() -> {
            long now = level.getGameTime();
            geodes.tick(storm, center, List.of(), true, slots, (member, point, margin) -> {}, rings, ids::incrementAndGet,
                    frame -> {
                        if (frame.phase() == StormGeodePackets.GATHER) gatherings.add(frame);
                        if (frame.phase() == StormGeodePackets.LIFT) lifts.add(frame);
                    });
            if (gatherings.size() == 1 && changed[0] < 0) {
                helper.assertTrue(gatherings.getFirst().seats().size() == 4, "Expected four original seats");
                level.setBlock(added, Blocks.BRICKS.defaultBlockState(), 3);
                geodes.terrainChanged(added);
                changed[0] = now;
            }
            if (gatherings.size() == 2 && changed[1] < 0) {
                var old = gatherings.getFirst();
                var fresh = gatherings.getLast();
                helper.assertTrue(old.id() != fresh.id() && fresh.seats().size() == 3, "The roster was not replaced");
                geodes.ready(new int[]{old.id()}, new int[]{old.seats().size()});
                changed[1] = now;
            }
            if (changed[1] >= 0 && now == changed[1] + 2) {
                helper.assertTrue(lifts.isEmpty(), "Readiness from the old roster started the lift");
                geodes.ready(new int[]{gatherings.getLast().id()}, new int[]{1});
            }
            helper.assertTrue(!lifts.isEmpty() && changed[1] >= 0 && now > changed[1] + 2,
                    "The revised geode is not lifted");
            storm.active = false;
            geodes.tick(storm, center, List.of(), false, slots, (member, point, margin) -> {}, rings, ids::incrementAndGet,
                    frame -> {});
            StormGeodeSable.find(level, lifts.getFirst().body()).remove();
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 40)
    public static void geodeRefillReachesExistingAirButRespectsWaterHeadAndObstacles(GameTestHelper helper) {
        var level = helper.getLevel();
        var entry = helper.absolutePos(new BlockPos(3, 4, 3)).atY(257);
        var air = entry.east();
        var above = air.above();
        var barrier = air.east();
        var closed = barrier.east();
        var lava = entry.south(4);
        level.setBlock(entry.west(), Blocks.WATER.defaultBlockState(), 2);
        level.setBlock(barrier, Blocks.BEDROCK.defaultBlockState(), 2);
        level.setBlock(lava.west(), Blocks.LAVA.defaultBlockState(), 2);
        helper.assertTrue(StormBlast.refillGeode(level, LongSet.of(entry.asLong(), air.asLong(), above.asLong(),
                barrier.asLong(), closed.asLong(), lava.asLong()), () -> {}), "No connected refill was queued");
        helper.succeedWhen(() -> {
            StormBlast.drain(level);
            helper.assertTrue(level.getFluidState(entry).isSource() && level.getFluidState(air).isSource(),
                    "The refill did not spread to existing interior air");
            helper.assertTrue(level.isEmptyBlock(above) && level.isEmptyBlock(closed) && level.isEmptyBlock(lava),
                    "The refill crossed the water head, barrier, or lava source");
        });
    }

    private static StormGeodeSeed.Candidate candidate(BlockPos pos, LongSet interior) {
        var shape = new Long2ByteOpenHashMap();
        shape.put(pos.asLong(), (byte) 1);
        shape.put(pos.east().asLong(), (byte) 2);
        shape.put(pos.south().asLong(), (byte) 3);
        return new StormGeodeSeed.Candidate(pos, Vec3.atCenterOf(pos), shape, new int[]{0, 1, 1, 1}, interior);
    }

    private static void runSable(GameTestHelper helper) {
        var level = helper.getLevel();
        helper.assertTrue(StormGeodeSable.ready(level), "Expected a Sable Rapier body");
        // GameTestServer picks a random site up to ten million blocks away.
        // Rapier's single-precision translations lose substep movement at those coordinates.
        BlockPos pos = new BlockPos(192, 193, 208);
        var forced = new java.util.ArrayList<net.minecraft.world.level.ChunkPos>();
        for (int x = 11; x <= 13; x++) for (int z = 12; z <= 13; z++) {
            if (level.setChunkForced(x, z, true)) forced.add(new net.minecraft.world.level.ChunkPos(x, z));
            level.getChunk(x, z);
        }
        for (BlockPos ground : BlockPos.betweenClosed(pos.offset(-3, -4, -3), pos.offset(15, -4, 3)))
            level.setBlock(ground, Blocks.STONE.defaultBlockState(), 3);
        for (BlockPos rock : List.of(pos, pos.east(), pos.south(), pos.above()))
            level.setBlock(rock, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        var body = StormGeodeSable.assemble(level, pos, List.of(pos, pos.east(), pos.south(), pos.above()));
        body.retain(true);
        double startingHeight = body.position().y;
        var fired = new java.util.concurrent.atomic.AtomicBoolean();
        var steps = new java.util.concurrent.atomic.AtomicInteger();
        Vec3 locked = Vec3.atBottomCenterOf(pos.offset(10, -3, 0));
        body.control = step -> {
            // Rapier commits the freshly assembled mass properties in its first native step.
            if (steps.incrementAndGet() <= 2) return;
            Vec3 from = body.position();
            Vec3 aim = locked.add(0, from.y - body.bounds().minY + .25, 0);
            var shot = StormGeodeMotion.solve(from, aim, step.gravity, step.drag, step.dt, 3, 72);
            if (shot == null) throw new IllegalStateException("No trajectory for the unobstructed fixture");
            step.impulse(shot.velocity().subtract(body.velocity()));
            body.control = null;
            body.armed = true;
            fired.set(true);
        };
        helper.runAtTickTime(8, () ->
                helper.assertTrue(body.position().y > startingHeight + 1,
                        "A mass-scaled impulse did not lift the body. fired=" + fired.get() + ", removed=" + body.removed()
                                + ", start=" + startingHeight + ", current=" + body.position() + ", velocity=" + body.velocity()));
        helper.succeedWhen(() -> {
            helper.assertTrue(body.impact != null && body.impact.y < startingHeight - 2,
                    "No static world contact was reported");
            helper.assertTrue(StormGeodeSeed.horizontalDistanceSquared(body.impact, locked) < 4,
                    "Impact " + body.impact + " missed locked position " + locked);
            body.remove();
            for (var chunk : forced) level.setChunkForced(chunk.x, chunk.z, false);
        });
    }
}
