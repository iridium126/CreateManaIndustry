package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIBlocks;
import java.util.BitSet;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.ItemStackHandler;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormWarehouseGameTests {
    private static final StormWarehouse.Port PORT = new StormWarehouse.Port(new UUID(0, 1), 1, 13, 0);

    @GameTest(template = "storm_combat_test")
    public static void warehouseQuotasAndComponents(GameTestHelper h) {
        var data = AllayStormData.create(BlockPos.ZERO, 2048, 1, 2);
        var reserved = new BitSet();
        reserved.set(1500);
        var w = new StormWarehouse(data, reserved);
        var pearl = new ItemStack(Items.ENDER_PEARL, 16);
        h.assertTrue(w.pickup(PORT, pearl, 1500) == null, "recruited another attack's member");
        for (int i = 0; i < 1023; i++) {
            var job = w.pickup(PORT, pearl, i);
            h.assertTrue(w.receive(job, PORT, pearl) == 16, "partial stack at " + i);
        }
        var last = w.pickup(PORT, pearl, 1023);
        var named = pearl.copy();
        named.set(DataComponents.CUSTOM_NAME, Component.literal("reserve"));
        h.assertTrue(w.pickup(PORT, named, 1024) == null, "empty reservation bypassed item quota");
        w.cancel(last);
        var replacement = w.pickup(PORT, named, 1024);
        h.assertTrue(w.receive(replacement, PORT, named.copyWithCount(7)) == 7, "did not release quota");
        h.assertTrue(w.pickup(PORT, pearl, 1025) == null, "merged different components");
        var topUp = w.pickup(PORT, named, 1025);
        h.assertTrue(topUp.member() == 1024 && w.receive(topUp, PORT, named) == 9, "exceeded pearl stack limit");
        h.assertTrue(w.total(Items.ENDER_PEARL) == 16384, "quota total");
        h.assertTrue(StormAttackMembers.available(data.count, data.dead, reserved) == 1023, "wrong recruitable count");
        var glass = new ItemStack(Items.GLASS);
        var pending = w.pickup(PORT, glass, 1025);
        w.close();
        h.assertTrue(w.receive(pending, PORT, glass) == 0 && reserved.cardinality() == 1 && reserved.get(1500),
                "old task crossed generation or cleared unrelated reservation");
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void warehouseAppearanceLifecycle(GameTestHelper h) {
        var data = AllayStormData.create(BlockPos.ZERO, 2048, 0, 9);
        var id = StormIdentity.of(h.getLevel(), data);
        var w = new StormWarehouse(data, new BitSet());
        var packets = new java.util.ArrayList<StormCargo>();
        var stack = new ItemStack(Items.GLASS, 32);
        w.receive(w.pickup(PORT, stack, 4), PORT, stack);
        w.appearances(id, false, packets::add);
        h.assertTrue(!packets.getFirst().reset() && packets.getFirst().entries()[0] == (4 << 4 | 4), "appearance");
        packets.clear();
        w.receive(w.pickup(PORT, stack, 5), PORT, stack);
        w.appearances(id, false, packets::add);
        h.assertTrue(packets.isEmpty(), "quantity-only update");
        w.appearances(id, true, packets::add);
        h.assertTrue(packets.getFirst().reset() && packets.getFirst().entries().length == 1, "join snapshot");
        w.retire(4);
        w.appearances(id, false, packets::add);
        h.assertTrue(packets.getLast().entries()[0] == 4 << 4, "missing clear");
        w.appearances(id, true, packets::add);
        h.assertTrue(packets.getLast().reset() && packets.getLast().entries().length == 0, "empty rejoin");
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void warehouseReloadTransferDeath(GameTestHelper h) {
        var level = h.getLevel();
        var data = AllayStormData.create(BlockPos.ZERO, 32, 0, 9);
        var w = new StormWarehouse(data, new BitSet());
        var offer = new ItemStack(Items.GLASS, 32);
        var input = new ItemStackHandler(1);
        input.setStackInSlot(0, offer.copy());
        var take = w.pickup(PORT, offer, 4);
        var stale = new StormWarehouse.Port(PORT.body(), 2, PORT.position(), 0);
        h.assertTrue(w.interact(take, stale, input, Vec3.ZERO, Vec3.ZERO) == 0
                && w.interact(take, PORT, input, Vec3.ZERO, new Vec3(8.01,0,0)) == 0, "invalid interaction");
        h.assertTrue(w.interact(take, PORT, input, Vec3.ZERO, new Vec3(8,0,0)) == 32
                && input.getStackInSlot(0).isEmpty(), "pickup");
        var old = w.delivery(PORT, offer);
        w.pickup(PORT, offer, 6);
        var codec = new AllayStormData.Serializer();
        var tag = codec.write(data, level.registryAccess());
        var loaded = codec.read(level, tag, level.registryAccess());
        var reserved = new BitSet();
        var current = new StormWarehouse(loaded, reserved);
        h.assertTrue(reserved.cardinality() == 1 && reserved.get(4) && current.total(Items.GLASS) == 32,
                "lost hand or saved transient task");
        input.setStackInSlot(0, offer.copyWithCount(61));
        var deliver = current.delivery(PORT, offer);
        h.assertTrue(current.delivery(PORT, offer) == null && current.interact(old, PORT, input, Vec3.ZERO, Vec3.ZERO) == 0,
                "double booked or replayed");
        h.assertTrue(current.interact(deliver, PORT, input, Vec3.ZERO, Vec3.ZERO) == 3
                && loaded.hands.snapshot(4).getCount() == 29 && input.getStackInSlot(0).getCount() == 64, "partial insertion");
        var interrupted = current.delivery(PORT, offer);
        var pos = Vec3.atCenterOf(h.absolutePos(new BlockPos(3,3,3)));
        AllayStormManager.applyMemberDamage(loaded, 4, 20);
        AllayStormManager.dropCargo(level, current, 4, pos);
        AllayStormManager.dropCargo(level, current, 4, pos);
        var drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(pos, pos).inflate(1), e -> e.getItem().is(Items.GLASS));
        h.assertTrue(drops.size() == 1 && drops.getFirst().getItem().getCount() == 29 && reserved.isEmpty()
                && current.total(Items.GLASS) == 0 && current.interact(interrupted, PORT, input, pos, pos) == 0, "death replay");
        h.succeed();
    }

    @GameTest(template = "storm_combat_test")
    public static void warehouseCompetingTransfers(GameTestHelper h) {
        var data = AllayStormData.create(BlockPos.ZERO, 32, 0, 9);
        var reserved = new BitSet();
        var w = new StormWarehouse(data, reserved);
        var stack = new ItemStack(Items.COBBLESTONE, 64);
        var slot = new ItemStackHandler(1);
        slot.setStackInSlot(0, stack.copy());
        var first = w.pickup(PORT, stack, 1);
        var second = w.pickup(PORT, stack, 2);
        h.assertTrue(w.interact(first, PORT, slot, Vec3.ZERO, Vec3.ZERO) == 64
                && w.interact(second, PORT, slot, Vec3.ZERO, Vec3.ZERO) == 0
                && !reserved.get(2) && w.total(Items.COBBLESTONE) == 64, "double extraction or leaked lock");
        w.receive(w.pickup(PORT, stack, 2), PORT, stack);
        var a = w.delivery(PORT, stack);
        var b = w.delivery(PORT, stack);
        h.assertTrue(w.interact(a, PORT, slot, Vec3.ZERO, Vec3.ZERO) == 64
                && w.interact(b, PORT, slot, Vec3.ZERO, Vec3.ZERO) == 0
                && slot.getStackInSlot(0).getCount() == 64 && w.total(Items.COBBLESTONE) == 64
                && reserved.cardinality() == 1 && reserved.get(b.member()), "last slot race");
        w.close();
        h.assertTrue(w.pickup(PORT, stack, 3) == null, "closed generation accepted work");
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
