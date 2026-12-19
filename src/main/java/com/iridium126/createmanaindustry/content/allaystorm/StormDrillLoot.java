package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.*;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/** Rendezvous for one beam only. Neither end may borrow a member from a later ring. */
final class StormDrillLoot {
    private record Drop(BlockPos point, ItemStack stack) {}
    private final List<Drop> drops = new ArrayList<>();
    private final List<StormWarehouse.Job> jobs = new ArrayList<>();
    private final ServerLevel level;
    private final StormWarehouse inventory;
    private final StormWarehouse.Port port;
    private final BooleanSupplier active;
    private int capacity;
    private boolean ended, done, closed;
    private StormMemberReturns.Release callback;
    private Vec3 center;
    private static final ItemStack SAMPLE = Items.COBBLESTONE.getDefaultInstance();

    StormDrillLoot(ServerLevel level, StormWarehouse inventory, int ring, int size, BooleanSupplier active) {
        this.level = level;
        this.inventory = inventory;
        this.active = active;
        port = new StormWarehouse.Port(UUID.randomUUID(),ring,0,0);
        capacity = Math.min(StormWarehouse.LIMIT,size)*SAMPLE.getMaxStackSize();
    }

    void offer(BlockPos point, ItemStack stack) {
        if (closed || done || capacity <= 0 || !active.getAsBoolean()
                || !level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOBLOCKDROPS)
                || !ItemStack.isSameItemSameComponents(SAMPLE,stack)) return;
        drops.add(new Drop(point.immutable(),stack.split(Math.min(capacity,stack.getCount()))));
        capacity -= drops.getLast().stack.getCount();
    }

    void release(int[] roster, BitSet gone, Vec3 center, StormMemberReturns.Release callback) {
        this.callback = callback;
        this.center = center;
        ended = true;
        int size = SAMPLE.getMaxStackSize();
        int needed = (done ? 0 : capacity) + drops.stream().mapToInt(d -> d.stack.getCount()).sum();
        for (int i = 0; i < roster.length; i++) if (!gone.get(i)) {
            var job = closed || needed <= 0 || !active.getAsBoolean() ? null
                    : inventory.pickup(port,SAMPLE.copyWithCount(size),roster[i],false);
            if (job == null) callback.accept(roster[i],center,2);
            else {
                jobs.add(job);
                needed -= size;
            }
        }
        if (done) settle();
    }

    void complete(boolean accepted) {
        done = true;
        if (!accepted) cancel();
        else if (ended) settle();
    }

    void cancel() {
        closed = true;
        settle();
    }

    private void settle() {
        int left = drops.stream().mapToInt(d -> d.stack.getCount()).sum();
        for (var job : jobs) {
            int n = closed || !active.getAsBoolean() || left == 0 ? 0 :
                    inventory.receive(job,port,SAMPLE.copyWithCount(Math.min(left,job.amount())));
            if (n == 0) {
                inventory.cancel(job);
                callback.accept(job.member(),center,2);
            } else left -= n;
        }
        jobs.clear();
        // At the item quota even the last partial hand can still take real drops.
        if (!closed && active.getAsBoolean() && left>0) {
            var topUp=inventory.pickup(port,SAMPLE.copyWithCount(left),-1);
            if (topUp!=null) left-=inventory.receive(topUp,port,SAMPLE.copyWithCount(topUp.amount()));
        }
        for (var drop : drops.reversed()) {
            if (left <= 0) break;
            var stack = drop.stack.split(Math.min(left,drop.stack.getCount()));
            left -= stack.getCount();
            Block.popResource(level,drop.point,stack);
        }
        drops.clear();
        closed = true;
    }
}
