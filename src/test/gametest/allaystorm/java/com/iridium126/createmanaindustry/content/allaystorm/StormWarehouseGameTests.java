package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIBlocks;
import java.util.BitSet;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormWarehouseGameTests {
    private static void receive(GameTestHelper h, StormWarehouse stock, int member, int count) {
        var job = stock.reservePickup(member);
        h.assertTrue(job != null && stock.receive(job, count) == count, "receive whole batch");
        h.assertTrue(stock.receive(job, count) == 0, "single settlement");
    }

    private static void advance(StormWarehouse stock, int ticks) {
        for (int i = 0; i < ticks; i++) stock.tick();
    }

    @GameTest(template = "storm_combat_test")
    public static void independentBatches(GameTestHelper h) {
        var data = AllayStormData.create(BlockPos.ZERO, 32, 0, 9);
        var reserved = new StormMemberRegistry();
        var stock = new StormWarehouse(data, reserved);
        for (int i = 0; i < 12; i++) receive(h, stock, i, i + 1);
        receive(h, stock, 12, 64);
        for (int tick = 1; tick <= 10240; tick++) {
            stock.tick();
            for (int i = 0; i < 13; i++) {
                int n = i == 12 ? 64 : i + 1;
                if (tick >= 160 * n) continue;
                var held = data.hands.snapshot(i);
                var expected = tick < 20 * n ? Items.COBBLESTONE : tick < 40 * n ? Items.GRAVEL
                        : tick < 80 * n ? Items.SAND : Items.GLASS;
                h.assertTrue(held.is(expected) && held.getCount() == n, "independent stage and size");
            }
            if (tick == 159) h.assertTrue(stock.available() == 0, "no early output");
            if (tick == 160) h.assertTrue(stock.available() == 1, "one item in eight seconds");
            if (tick == 10239) h.assertTrue(stock.available() == 78, "full stack not yet ready");
        }
        h.assertTrue(stock.available() == 142 && reserved.mask().cardinality() == 3, "compact only amethyst");
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void drillSettlementAndAppearance(GameTestHelper h) {
        var level = h.getLevel();
        var data = AllayStormData.create(BlockPos.ZERO, 32, 0, 9);
        var stock = new StormWarehouse(data, new StormMemberRegistry());
        var loot = new StormDrillLoot(level, stock, 2, () -> true);
        var pos = h.absolutePos(new BlockPos(2, 2, 2));
        var point = net.minecraft.world.phys.Vec3.atCenterOf(pos);
        var stack = new net.minecraft.world.item.ItemStack(Items.COBBLESTONE, 7);
        loot.offer(pos, stack);
        loot.complete(true);
        loot.release(new int[]{3, 4}, new BitSet(), point, (id, at, margin) ->
                h.assertTrue(id == 4, "only unused member returns"));
        h.assertTrue(stack.isEmpty() && stock.count(3) == 7, "actual drops transferred");
        var extra = new StormDrillLoot(level, stock, 1, () -> true);
        extra.offer(pos, new net.minecraft.world.item.ItemStack(Items.COBBLESTONE, 2));
        extra.complete(true);
        extra.release(new int[]{3}, new BitSet(), point, (id, at, margin) -> {});
        var drops = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(pos), e -> e.getItem().is(Items.COBBLESTONE));
        h.assertTrue(stock.count(3) == 7 && drops.stream().mapToInt(e -> e.getItem().getCount()).sum() == 2,
                "surplus drops stay in the world");
        var identity = StormIdentity.of(level, data);
        var stages = new int[]{0, 140, 140, 280, 560};
        for (int stage = 0; stage < stages.length; stage++) {
            advance(stock, stages[stage]);
            var packets = new java.util.ArrayList<StormCargo>();
            stock.appearances(identity, false, packets::add);
            h.assertTrue(packets.size() == 1 && java.util.Arrays.equals(packets.getFirst().entries(),
                    new int[]{(3 << 4) | (stage + 1)}), "one delta per stage");
            h.assertTrue(!stock.hasChanges(), "delta consumed");
        }
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void resumeAndRetire(GameTestHelper h) {
        var level = h.getLevel();
        var data = AllayStormData.create(BlockPos.ZERO, 32, 0, 9);
        var stock = new StormWarehouse(data, new StormMemberRegistry());
        receive(h, stock, 4, 2);
        advance(stock, 93);
        receive(h, stock, 5, 1);
        advance(stock, 20);
        var codec = new AllayStormData.Serializer();
        var loaded = codec.read(level, codec.write(data, level.registryAccess()), level.registryAccess());
        var reserved = new StormMemberRegistry();
        var restored = new StormWarehouse(loaded, reserved);
        h.assertTrue(restored.retire(5).is(Items.GRAVEL) && !reserved.get(5), "drop current stage");
        advance(restored, 206);
        h.assertTrue(restored.available() == 0 && loaded.hands.snapshot(4).is(Items.GLASS), "resume remaining ticks");
        restored.tick();
        h.assertTrue(restored.available() == 2 && !restored.holds(5), "no stale conversion");
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void sphereFallbackCancellationAndTimeout(GameTestHelper h) {
        var level = h.getLevel();
        var origin = h.absolutePos(new BlockPos(2,2,2)).atY(240);
        var center = net.minecraft.world.phys.Vec3.atCenterOf(origin.below(32));
        var data = AllayStormData.create(origin, 16384, 0, 9);
        var registry = new StormMemberRegistry();
        var stock = new StormWarehouse(data,registry);
        for (int i=0; i<5; i++) receive(h,stock,i,i==4 ? 1 : 64);
        advance(stock,10240);
        var sites = new StormStructureController(level);
        sites.inventory = stock;
        sites.navigation = new StormChase();
        var observer = new net.neoforged.neoforge.common.util.FakePlayer(level,
                new com.mojang.authlib.GameProfile(UUID.randomUUID(),"SphereObserver"));
        sites.observers(java.util.List.of(observer));
        var identity = StormIdentity.of(level,data);
        var frames = new java.util.ArrayList<StormFormationPackets.Frame>();
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        sites.registerSphere(origin,data,center,observer,null,registry,ids::incrementAndGet,identity,frames::add);
        var frame = frames.getFirst();
        h.assertTrue(frame.shaftRadius() == 0 && frame.body() == null && frame.seats().size() == 186
                && frame.seats().stream().allMatch(s -> s.route().isEmpty()), "free-space roster");
        h.assertTrue(stock.available() == 0, "stock locked while assembling");
        sites.advanceSpheres(data,center,false,registry,(m,p,r) -> {},identity,frames::add);
        h.assertTrue(stock.available() == 257 && registry.mask().cardinality() == 5, "fallback cancellation releases crew and stock");
        sites.registerSphere(origin,data,center,null,origin.below(16),registry,ids::incrementAndGet,identity,frames::add);
        int deadline = StormSphereAttack.duration(32,AllayStormData.vortexRadius(data.count));
        for (int tick=0;tick<deadline+StormAttackScheduler.DOME_RECEIPT_GRACE;tick++)
            h.assertTrue(sites.advanceSpheres(data,center,false,registry,(m,p,r) -> {},identity,frames::add),
                    "mountain gather is independent of player fallback");
        sites.advanceSpheres(data,center,false,registry,(m,p,r) -> {},identity,frames::add);
        h.assertTrue(stock.available() == 257 && registry.mask().cardinality() == 5
                && sites.spheres.stats.get(StormAttackStats.Reason.GATHER_TIMEOUT) == 1, "bounded mountain timeout");
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void sphereReservation(GameTestHelper h) {
        var data = AllayStormData.create(BlockPos.ZERO, 32, 0, 9);
        var stock = new StormWarehouse(data, new StormMemberRegistry());
        for (int i = 0; i < 4; i++) receive(h, stock, i, 64);
        advance(stock, 10240);
        var sphere = new StormSphere(stock);
        h.assertTrue(!sphere.reserve(), "256 blocks cannot make a sphere");
        receive(h, stock, 4, 1);
        advance(stock, 160);
        h.assertTrue(sphere.reserve() && sphere.valid(), "reserve 257");
        receive(h, stock, 5, 1);
        advance(stock, 160);
        h.assertTrue(sphere.valid() && stock.available() == 1, "locked stack excluded from merging");
        sphere.charge();
        sphere.cancel();
        h.assertTrue(stock.available() == 258, "refund entire sphere");
        stock.tick();
        h.assertTrue(sphere.reserve(), "reserve after refund");
        sphere.charge();
        sphere.commit(UUID.randomUUID());
        h.assertTrue(stock.available() == 1, "exact sphere debit");
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void geodePowerMaterials(GameTestHelper h) {
        for (var block : new net.minecraft.world.level.block.Block[]{Blocks.AMETHYST_BLOCK, Blocks.BUDDING_AMETHYST})
            h.assertTrue(StormGeodeSeed.material(block.defaultBlockState()) == 3, "missing inner layer");
        if (CMIBlocks.AMETHYST_THRUSTER != null)
            h.assertTrue(StormGeodeSeed.material(CMIBlocks.AMETHYST_THRUSTER.getDefaultState()) == 3, "thruster");
        for (var block : new net.minecraft.world.level.block.Block[]{Blocks.CALCITE, Blocks.SMOOTH_BASALT,
                Blocks.SMALL_AMETHYST_BUD, Blocks.AMETHYST_CLUSTER, Blocks.BARREL})
            h.assertTrue(StormGeodeSeed.material(block.defaultBlockState()) != 3, "unexpected power from " + block);
        h.succeed();
    }
}
