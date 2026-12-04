package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastPacket;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormBlastGameTests {
    @GameTest(template = "storm_combat_test", batch = "storm_blast_water", timeoutTicks = 40)
    public static void ordinaryBlastOnlyRefillsWithWater(GameTestHelper helper) {
        var level = helper.getLevel();
        var entry = helper.absolutePos(new BlockPos(2, 0, 2)).atY(255);
        for (var fluid : List.of(Blocks.WATER, Blocks.LAVA)) {
            var cell = fluid == Blocks.WATER ? entry : entry.east(12);
            level.getChunkAt(cell);
            level.setBlock(cell, Blocks.WHITE_WOOL.defaultBlockState(), 2);
            level.setBlock(cell.above(), fluid.defaultBlockState(), 2);
            helper.assertTrue(StormBlast.explode(level, Vec3.atCenterOf(cell)).contains(cell),
                    "Fluid prevented the regular blast from clearing terrain");
            if (fluid == Blocks.WATER) helper.assertTrue(level.getFluidState(cell).is(FluidTags.WATER), "Water did not refill");
            else helper.assertTrue(level.isEmptyBlock(cell), "The regular blast refilled with lava");
        }
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", batch = "storm_blast_queue", timeoutTicks = 40)
    public static void unfinishedBlastKeepsItsPlaceAheadOfLargeRefill(GameTestHelper helper) {
        var level = helper.getLevel();
        var start = helper.absolutePos(new BlockPos(2, 0, 2)).atY(290);
        var source = start.west();
        var footprint = new LongOpenHashSet();
        int width = 46;
        for (int x = 0; x < width; x++) for (int z = 0; z < width; z++) {
            var cell = start.offset(x, 0, z);
            level.getChunkAt(cell);
            footprint.add(cell.asLong());
        }
        level.getChunkAt(source);
        level.setBlock(source, Blocks.WATER.defaultBlockState(), 2);

        var order = new ArrayList<String>();
        var blastPos = start.above(10);
        level.setBlock(blastPos, Blocks.WHITE_WOOL.defaultBlockState(), 2);
        StormBlast.enqueueBeam(level, new BlockHitResult(Vec3.atCenterOf(blastPos), Direction.EAST, blastPos, false),
                blastPos::equals, true, result -> {
                    helper.assertTrue(result.accepted() && result.removed().contains(blastPos), "The queued blast did not finish");
                    order.add("blast");
                });
        helper.assertTrue(StormBlast.refillGeode(level, footprint, () -> order.add("refill")), "No refill queued");
        var clock = new AtomicLong();
        StormBlast.drain(level.getServer(), () -> clock.getAndAdd(1_000_000_000));
        StormBlast.drain(level.getServer(), () -> 0);
        helper.assertTrue(order.isEmpty() && level.isEmptyBlock(start), "A second drain or a later job bypassed the deadline");

        helper.runAfterDelay(1, () -> {
            try {
                StormBlast.drain(level.getServer(), () -> 0);
                helper.assertTrue(order.equals(List.of("blast", "refill")), "The queue did not resume in submission order");
                helper.assertTrue(footprint.longStream().allMatch(key -> level.getFluidState(BlockPos.of(key)).isSource()),
                        "A per-tick cell cap prevented the full refill while time remained");
            } finally {
                level.setBlock(source, Blocks.AIR.defaultBlockState(), 2);
                footprint.longStream().forEach(key -> level.setBlock(BlockPos.of(key), Blocks.AIR.defaultBlockState(), 2));
            }
            helper.succeed();
        });
    }

    @GameTest(template = "storm_combat_test", batch = "storm_blast_debris", timeoutTicks = 40)
    public static void geodeImpactFinishesBodyBeforeDamageAndFillsDryAndWetTerrain(GameTestHelper helper) {
        var level = helper.getLevel();
        var dry = helper.absolutePos(new BlockPos(3, 0, 3)).atY(266);
        var wet = dry.east(12);
        var body = dry.above(12);
        var rejected = dry.west();
        level.getChunkAt(wet);
        for (var cell : List.of(dry, wet)) {
            level.setBlock(cell, Blocks.WHITE_WOOL.defaultBlockState(), 2);
            level.setBlock(cell.below(), Blocks.STONE.defaultBlockState(), 2);
        }
        level.setBlock(dry.east(), Blocks.STONE.defaultBlockState(), 2);
        level.setBlock(dry.above(), Blocks.STONE.defaultBlockState(), 2);
        level.setBlock(rejected, Blocks.DIRT.defaultBlockState(), 2);
        level.setBlock(wet.above(), Blocks.WATER.defaultBlockState(), 2);
        level.setBlock(body, Blocks.SMOOTH_BASALT.defaultBlockState(), 2);
        float power = 1.4f;
        long drySeed = 42L;
        long wetSeed = 43L;

        var pig = EntityType.PIG.create(level);
        if (pig == null) throw new IllegalStateException("Could not create the blast target");
        pig.setPos(Vec3.atCenterOf(dry.north()).add(0, -.5, 0));
        level.addFreshEntity(pig);
        float health = pig.getHealth();
        var order = new ArrayList<String>();
        Consumer<ExplosionEvent.Detonate> protect = event -> {
            if (event.getLevel() == level && event.getExplosion().center().equals(Vec3.atCenterOf(dry))) {
                helper.assertTrue(event.getAffectedBlocks().remove(rejected), "Protected surface was not in the blast plan");
                order.add("approval");
            }
        };
        var decay = level.getGameRules().getRule(GameRules.RULE_MOB_EXPLOSION_DROP_DECAY);
        boolean oldDecay = decay.get();
        decay.set(false, level.getServer());
        NeoForge.EVENT_BUS.addListener(protect);
        try {
            var dryImpact = new StormBlast.BodyPlan(List.of(body), drySeed, () -> {
                helper.assertTrue(level.isEmptyBlock(body) && level.getBlockState(dry).is(Blocks.WHITE_WOOL),
                        "The terrain started clearing before the body was finished");
                helper.assertTrue(pig.getHealth() == health, "Damage ran before body cleanup");
                helper.assertTrue(!level.getEntitiesOfClass(ItemEntity.class, new AABB(body).inflate(1),
                        item -> item.getItem().is(Blocks.SMOOTH_BASALT.asItem())).isEmpty(), "The body drop was not submitted before cleanup");
                order.add("body");
            }, () -> {
                helper.assertTrue(pig.getHealth() < health, "Damage had not run when the impact was announced");
                order.add("impact");
            });
            StormBlast.impactNow(level, Vec3.atCenterOf(dry), power, unused -> true, dryImpact,
                    result -> {
                        helper.assertTrue(result.accepted(), "The dry impact was rejected");
                        order.add("dry finished");
                    });
            var wetImpact = new StormBlast.BodyPlan(List.of(), wetSeed, () -> {}, () -> {});
            StormBlast.impactNow(level, Vec3.atCenterOf(wet), power, unused -> true, wetImpact,
                    result -> helper.assertTrue(result.accepted(), "The flooded impact was rejected"));
            StormBlast.drain(level.getServer(), () -> 0);
        } finally {
            NeoForge.EVENT_BUS.unregister(protect);
            decay.set(oldDecay, level.getServer());
            pig.discard();
        }

        helper.assertTrue(order.equals(List.of("approval", "body", "impact", "dry finished")), "Unexpected impact phases " + order);
        helper.assertTrue(level.isEmptyBlock(dry) && level.getFluidState(wet).is(FluidTags.WATER), "Unexpected crater fill");
        helper.assertTrue(level.isEmptyBlock(dry.below()) && level.isEmptyBlock(dry.east()),
                "The analytic crater did not clear its floor");
        helper.assertTrue(level.isEmptyBlock(wet.below()) || level.getFluidState(wet.below()).is(FluidTags.WATER),
                "The flooded crater did not clear its floor");
        helper.assertTrue(level.getBlockState(dry.above()).is(Blocks.STONE), "A fragment replaced the ceiling");
        helper.assertTrue(level.getBlockState(rejected).is(Blocks.DIRT), "A fragment bypassed explosion protection");
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", batch = "storm_blast_radius", timeoutTicks = 200)
    public static void powerTwentyCarvesAboutFortyBlockRadius(GameTestHelper helper) {
        var level = helper.getLevel();
        var center = helper.absolutePos(new BlockPos(40, 0, 40)).atY(300);
        int filled = 50, loaded = 52;
        for (int x = (center.getX() - loaded) >> 4; x <= (center.getX() + loaded) >> 4; x++)
            for (int z = (center.getZ() - loaded) >> 4; z <= (center.getZ() + loaded) >> 4; z++) level.getChunk(x, z);
        for (int x = -filled; x <= filled; x++) for (int z = -filled; z <= filled; z++) {
            if (x * x + z * z > filled * filled) continue;
            level.setBlock(center.offset(x, 0, z), Blocks.STONE.defaultBlockState(), 2);
        }
        boolean[] accepted = new boolean[1];
        var griefing = level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING);
        boolean previousGriefing = griefing.get();
        griefing.set(true, level.getServer());
        long started = System.nanoTime();
        var commit = StormBlast.impactNow(level, Vec3.atCenterOf(center), 20, unused -> true,
                new StormBlast.BodyPlan(List.of(), 42L, () -> {}, () -> {}),
                result -> accepted[0] = result.accepted());
        griefing.set(previousGriefing, level.getServer());
        long planNanos = System.nanoTime() - started;
        helper.runAfterDelay(1, () -> awaitPowerTwenty(helper, level, center, accepted, commit, planNanos, 0));
    }

    private static void awaitPowerTwenty(GameTestHelper helper, ServerLevel level, BlockPos center,
                                         boolean[] accepted, BlastCommit commit, long planNanos, int ticks) {
        StormBlast.drain(level.getServer(), () -> 0);
        if (commit != null)
            helper.assertTrue(commit.lastCells() <= BlastCommit.CELLS_PER_TICK, "The terrain budget was exceeded");
        if ((!accepted[0] || commit != null && !commit.done()) && ticks < 120) {
            helper.runAfterDelay(1, () -> awaitPowerTwenty(helper, level, center, accepted, commit, planNanos, ticks + 1));
            return;
        }
        helper.assertTrue(accepted[0], "The power-20 impact was rejected");
        helper.assertTrue(commit == null || commit.done(), "The power-20 crater did not finish");
        if (commit != null) helper.assertTrue(commit.plan().full > 0 && commit.plan().partial > 0,
                "The crater plan was not sectioned: " + commit.plan().full + "/" + commit.plan().partial);
        int cleared = 0, max = 0;
        for (int x = -50; x <= 50; x++) for (int z = -50; z <= 50; z++) {
            if (x * x + z * z > 50 * 50 || !level.isEmptyBlock(center.offset(x, 0, z))) continue;
            cleared++;
            max = Math.max(max, (int) Math.ceil(Math.sqrt(x * x + z * z)));
        }
        helper.assertTrue(cleared > 3000, "The power-20 crater was too small: " + cleared);
        helper.assertTrue(max >= 36 && max <= 46, "The power-20 crater radius was " + max);
        System.out.printf(java.util.Locale.ROOT,
                "Storm blast power 20: plan %.3f ms, sections %d/%d/%d, cleared %d, radius %d, ticks %d%n",
                planNanos / 1e6, commit == null ? 0 : commit.plan().full, commit == null ? 0 : commit.plan().partial,
                commit == null ? 0 : commit.plan().skip, cleared, max, ticks);
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", batch = "storm_blast_body_budget", timeoutTicks = 40)
    public static void impactEffectsRunWithZeroBodyBudget(GameTestHelper helper) {
        var level = helper.getLevel();
        var impact = helper.absolutePos(new BlockPos(3, 0, 3)).atY(286);
        var body = impact.above(4);
        level.getChunkAt(body);
        level.setBlock(impact, Blocks.WHITE_WOOL.defaultBlockState(), 2);
        level.setBlock(body, Blocks.SMOOTH_BASALT.defaultBlockState(), 2);
        var pig = EntityType.PIG.create(level);
        if (pig == null) throw new IllegalStateException("Could not create the blast target");
        pig.setPos(Vec3.atCenterOf(impact.north()).add(0, -.5, 0));
        level.addFreshEntity(pig);
        float health = pig.getHealth();
        var order = new ArrayList<String>();
        int previous = StormBlastImpact.bodyCells;
        var griefing = level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING);
        boolean previousGriefing = griefing.get();
        StormBlastImpact.bodyCells = 0;
        griefing.set(true, level.getServer());
        try {
            StormBlast.impactNow(level, Vec3.atCenterOf(impact), 1.4f, unused -> true,
                    new StormBlast.BodyPlan(List.of(body), () -> order.add("body"), () -> order.add("impact")),
                    result -> order.add(result.accepted() ? "accepted" : "rejected"));
            helper.assertTrue(!level.isEmptyBlock(body), "The zero-budget body was cleared on the impact tick");
            helper.assertTrue(pig.getHealth() < health, "Damage waited for the body");
            helper.assertTrue(order.equals(List.of("impact", "accepted")), "Unexpected zero-budget order " + order);
            StormBlastImpact.bodyCells = previous;
            helper.succeedWhen(() -> {
                StormBlast.drain(level.getServer(), () -> 0);
                helper.assertTrue(level.isEmptyBlock(body), "The deferred body never finished");
                helper.assertTrue(order.equals(List.of("impact", "accepted", "body")),
                        "Unexpected deferred order " + order);
            });
        } finally {
            StormBlastImpact.bodyCells = previous;
            griefing.set(previousGriefing, level.getServer());
            pig.discard();
        }
    }

    @GameTest(template = "storm_combat_test", batch = "storm_blast_body_drops", timeoutTicks = 40)
    public static void bodyDropsAggregatePerState(GameTestHelper helper) {
        var level = helper.getLevel();
        var impact = helper.absolutePos(new BlockPos(3, 0, 3)).atY(292);
        var body = new ArrayList<BlockPos>();
        for (int i = 0; i < 200; i++) {
            var pos = impact.above(6).east(i % 20).south(i / 20);
            level.getChunkAt(pos);
            level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 2);
            body.add(pos);
        }
        var griefing = level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING);
        boolean previousGriefing = griefing.get();
        var decay = level.getGameRules().getRule(GameRules.RULE_MOB_EXPLOSION_DROP_DECAY);
        boolean previousDecay = decay.get();
        griefing.set(true, level.getServer());
        decay.set(false, level.getServer());
        try {
            boolean[] accepted = new boolean[1];
            StormBlast.impactNow(level, Vec3.atCenterOf(impact), 1.4f, unused -> true,
                    new StormBlast.BodyPlan(body, () -> {}, () -> {}), result -> accepted[0] = result.accepted());
            helper.assertTrue(accepted[0], "The body impact was rejected");
            helper.succeedWhen(() -> {
                StormBlast.drain(level.getServer(), () -> 0);
                for (var pos : body) helper.assertTrue(level.isEmptyBlock(pos), "The body was not cleared: " + pos);
                var items = level.getEntitiesOfClass(ItemEntity.class, new AABB(impact.above(6)).inflate(32),
                        item -> item.getItem().is(Blocks.SMOOTH_BASALT.asItem()));
                int count = 0;
                for (var item : items) count += item.getItem().getCount();
                helper.assertTrue(count == body.size(), "Aggregated body drops lost items: " + count);
                helper.assertTrue(items.size() <= BlastCommit.DropBuffer.MAX_ENTRIES,
                        "Too many body drop entities: " + items.size());
            });
        } finally {
            griefing.set(previousGriefing, level.getServer());
            decay.set(previousDecay, level.getServer());
        }
    }

    @GameTest(template = "storm_combat_test", batch = "storm_blast_packets", timeoutTicks = 20)
    public static void gpuPacketBatching(GameTestHelper helper) {
        var cells = new ArrayList<BlockPos>();
        var origin = new BlockPos(0, 0, 0);
        for (int x = 0; x < 20; x++) for (int y = 0; y < 20; y++) for (int z = 0; z < 20; z++)
            cells.add(origin.offset(x, y, z));
        var packets = new ArrayList<ClientboundStormBlastPacket>();
        new StormRings().sendBlasts(new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 1L),
                cells, packets::add);
        helper.assertFalse(packets.isEmpty(), "No blast packets were produced");
        long revision = 0;
        int total = 0;
        for (var packet : packets) {
            int size = 0;
            for (var group : packet.groups()) size += group.cells().length;
            helper.assertTrue(size <= ClientboundStormBlastPacket.MAX_ENTRIES, "Packet exceeded the cell budget");
            helper.assertTrue(packet.groups().size() <= ClientboundStormBlastPacket.MAX_SECTIONS,
                    "Packet exceeded the section budget");
            helper.assertTrue(packet.revision() > revision, "Packet revisions were not monotonic");
            revision = packet.revision();
            total += size;
        }
        helper.assertTrue(total == cells.size(), "Packets lost cells: " + total + "/" + cells.size());
        helper.succeed();
    }
}
