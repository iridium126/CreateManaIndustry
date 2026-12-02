package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.LongStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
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
        var start = helper.absolutePos(new BlockPos(2, 0, 2)).atY(300);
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
        StormBlast.drain(level.getServer(), () -> clock.getAndAdd(1_000_000));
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
    public static void geodeImpactFinishesBodyBeforeDamageAndDecoratesDryAndWetTerrain(GameTestHelper helper) {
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
        long drySeed = seedFor(dry, power, dry.below(), dry.east(), dry.above(), rejected);
        long wetSeed = seedFor(wet, power, wet.below());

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
            var dryImpact = new StormBlast.GeodeImpact(List.of(body), drySeed, () -> true, () -> {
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
            StormBlast.enqueueGeodeImpact(level, Vec3.atCenterOf(dry), power, unused -> true, dryImpact,
                    result -> {
                        helper.assertTrue(result.accepted(), "The dry impact was rejected");
                        order.add("dry finished");
                    });
            var wetImpact = new StormBlast.GeodeImpact(List.of(), wetSeed, () -> true, () -> {}, () -> {});
            StormBlast.enqueueGeodeImpact(level, Vec3.atCenterOf(wet), power, unused -> true, wetImpact,
                    result -> helper.assertTrue(result.accepted(), "The flooded impact was rejected"));
            StormBlast.drain(level.getServer(), () -> 0);
        } finally {
            NeoForge.EVENT_BUS.unregister(protect);
            decay.set(oldDecay, level.getServer());
            pig.discard();
        }

        helper.assertTrue(order.equals(List.of("approval", "body", "impact", "dry finished")), "Unexpected impact phases " + order);
        helper.assertTrue(level.isEmptyBlock(dry) && level.getFluidState(wet).is(FluidTags.WATER), "Unexpected crater fill");
        for (var cell : List.of(dry.below(), dry.east())) assertFragment(helper, level, cell, dry, power, drySeed);
        assertFragment(helper, level, wet.below(), wet, power, wetSeed);
        helper.assertTrue(level.getBlockState(dry.above()).is(Blocks.STONE), "A fragment replaced the ceiling");
        helper.assertTrue(level.getBlockState(rejected).is(Blocks.DIRT), "A fragment bypassed explosion protection");
        helper.succeed();
    }

    private static long seedFor(BlockPos impact, float power, BlockPos... surfaces) {
        var point = Vec3.atCenterOf(impact);
        return LongStream.range(0, 100_000).filter(seed -> {
            for (var surface : surfaces) if (StormBlast.craterFragment(surface, point, power, seed) == null) return false;
            return true;
        }).findFirst().orElseThrow();
    }

    private static void assertFragment(GameTestHelper helper, ServerLevel level, BlockPos cell, BlockPos impact, float power, long seed) {
        helper.assertTrue(level.getBlockState(cell) == StormBlast.craterFragment(cell, Vec3.atCenterOf(impact), power, seed),
                "Wrong shell fragment at " + cell);
    }
}
