package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Integer lattice shared by the readiness denominator, debit and plot writer. */
final class StormSphere {
    static final List<BlockPos> CELLS;
    static final List<StormGeodeAttack.CarrySeat> SEATS;
    static {
        var cells = new LinkedHashSet<BlockPos>();
        for (var p : BlockPos.betweenClosed(-4,-4,-4,4,4,4))
            if (p.distSqr(BlockPos.ZERO) <= 16) cells.add(p.immutable());
        var outside = new LinkedHashSet<BlockPos>();
        for (var p : cells) for (var side : Direction.values()) outside.add(p.relative(side));
        outside.removeAll(cells);
        CELLS = List.copyOf(cells);
        SEATS = outside.stream().map(p -> StormGeodeAttack.seatAt(p.asLong())).toList();
    }

    final UUID operation = UUID.randomUUID();
    final StormWarehouse stock;
    final List<StormWarehouse.Job> materials = new ArrayList<>();
    private int charged;
    private boolean committed;

    StormSphere(StormWarehouse stock) { this.stock = stock; }

    boolean reserve() {
        if (committed || !materials.isEmpty() || stock.total(Items.AMETHYST_BLOCK) < CELLS.size()) return false;
        int left = CELLS.size();
        var port = new StormWarehouse.Port(operation,0,0,-1);
        while (left > 0 && materials.size() < SEATS.size()) {
            var job = stock.delivery(port,new ItemStack(Items.AMETHYST_BLOCK,left));
            if (job == null) break;
            left -= job.amount();
            materials.add(job);
        }
        if (left == 0) return true;
        cancel();
        return false;
    }

    boolean valid() {
        int sum = 0;
        for (var job : materials) {
            if (!stock.locked(job)) return false;
            sum += job.amount();
        }
        return sum == CELLS.size();
    }

    CompoundTag manifest(long epoch) {
        var tag = new CompoundTag();
        tag.putUUID("Operation",operation);
        tag.putLong("Epoch",epoch);
        int[] entries = new int[materials.size()*3];
        int i=0;
        for (var job : materials) {
            entries[i++] = job.member();
            entries[i++] = stock.count(job.member());
            entries[i++] = job.amount();
        }
        tag.putIntArray("Debits",entries);
        return tag;
    }

    void charge() {
        if (committed || !valid()) throw new IllegalStateException("Lost sphere reservation");
        for (var job : materials) {
            stock.consume(job,job.amount());
            charged++;
        }
    }

    void commit(UUID body) {
        if (charged == 0 || charged != materials.size()) throw new IllegalStateException();
        stock.receipts().put(operation,body);
        committed = true;
    }

    void cancel() {
        if (committed) return;
        while (charged > 0) stock.refund(materials.get(--charged));
        materials.forEach(stock::cancel);
        materials.clear();
    }
}
