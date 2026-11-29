package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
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

    @GameTest(template = "storm_combat_test", timeoutTicks = 260)
    public static void drillingUsesStormRingsAndLeavesTheShellForAssembly(GameTestHelper helper) {
        if (!ModList.get().isLoaded("sable")) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(3, 5, 3)).atY(235);
        BlockPos overhead = pos.above(3);
        level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(pos.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(pos.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        level.setBlock(overhead, Blocks.WHITE_WOOL.defaultBlockState(), 3);
        var shape = new it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap();
        shape.put(pos.asLong(), (byte) 1);
        shape.put(pos.east().asLong(), (byte) 2);
        shape.put(pos.south().asLong(), (byte) 3);
        Vec3 center = Vec3.atCenterOf(pos);
        long start = level.getGameTime();
        var storm = AllayStormData.create(pos, 4096, start, 17);
        var rings = new StormRings();
        var geodes = new StormGeodeAttack(level);
        var slots = new java.util.BitSet();
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        var bodyIds = new java.util.ArrayList<java.util.UUID>();
        var fired = new java.util.concurrent.atomic.AtomicBoolean();
        var prepared = new java.util.concurrent.atomic.AtomicBoolean();
        var candidate = new StormGeodeSeed.Candidate(pos, center, shape, new int[]{0, 1, 1, 1});
        helper.assertTrue(geodes.admit(candidate, ids.incrementAndGet(), start), "Could not reserve the synthetic geode");
        java.util.function.Consumer<StormGeodePackets.Frame> frames = frame -> {
            if (frame.phase() == StormGeodePackets.GATHER) {
                helper.assertTrue(fired.get() && level.isEmptyBlock(overhead), "Crew assembled before a StormRing cleared the shaft");
                helper.assertTrue(level.getBlockState(pos).is(Blocks.SMOOTH_BASALT)
                        && level.getBlockState(pos.east()).is(Blocks.CALCITE)
                        && level.getBlockState(pos.south()).is(Blocks.AMETHYST_BLOCK), "Excavation damaged the geode");
                prepared.set(true);
                geodes.ready(new int[]{frame.id()}, new int[]{frame.seats().size()});
            }
            if (frame.phase() == StormGeodePackets.LIFT) bodyIds.add(frame.body());
        };
        helper.succeedWhen(() -> {
            long now = level.getGameTime();
            Vec3 stormCenter = center.add(0, 54, 0);
            geodes.tick(storm, stormCenter, List.of(), true, slots, (m, point, margin) -> {},
                    rings, ids::incrementAndGet, frames);
            rings.tick(level, storm, stormCenter, List.of(), List.of(), slots, (m, point, margin) -> {},
                    StormNearbyRoster.lazy(storm, stormCenter, now + 4, slots), ids::incrementAndGet, packet -> {
                        for (var frame : packet.frames()) {
                            if (frame.phase() == StormRingGeometry.HOLDING) rings.ready(now, frame.phase(), new int[]{frame.id()});
                            if (frame.phase() == StormRingGeometry.FIRING) fired.set(true);
                        }
                    }, packet -> {});
            helper.assertTrue(prepared.get() && !bodyIds.isEmpty(), "The geode has not assembled");
            var body = StormGeodeSable.find(level, bodyIds.getFirst());
            helper.assertTrue(body != null && body.position().y > pos.getY() + 1.5, "The assembled shell has not lifted");
            storm.active = false;
            geodes.tick(storm, stormCenter, List.of(), false, slots, (m, point, margin) -> {},
                    rings, ids::incrementAndGet, frames);
            body.remove();
        });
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
