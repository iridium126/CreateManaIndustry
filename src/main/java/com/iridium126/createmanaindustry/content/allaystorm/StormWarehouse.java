package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Server thread only. A hand keeps its entire batch until crystallization. */
final class StormWarehouse {
    static final int LIMIT = 1024;
    private static final int MERGES_PER_TICK = 16;
    private static final int STACK_SIZE = Items.AMETHYST_BLOCK.getDefaultMaxStackSize();

    private record Conversion(int member, long due) {}

    static final class Hands {
        private long clock;
        private final Int2ObjectOpenHashMap<Conversion> conversions = new Int2ObjectOpenHashMap<>();
        int mountainCooldown;
        final Map<UUID, UUID> receipts = new HashMap<>();
        private final Int2ObjectOpenHashMap<ItemStack> stacks = new Int2ObjectOpenHashMap<>();

        ItemStack snapshot(int member) {
            return stacks.getOrDefault(member, ItemStack.EMPTY).copy();
        }

        void write(CompoundTag tag, HolderLookup.Provider registries) {
            if (mountainCooldown>0) tag.putInt("MountainCooldown",mountainCooldown);
            if (!receipts.isEmpty()) {
                var ledger = new ListTag();
                receipts.forEach((operation,body) -> {
                    var entry = new CompoundTag();
                    entry.putUUID("Operation",operation);
                    entry.putUUID("Body",body);
                    ledger.add(entry);
                });
                tag.put("SphereReceipts",ledger);
            }
            if (stacks.isEmpty()) return;
            var rows = new ListTag();
            for (var e : stacks.int2ObjectEntrySet()) {
                var row = new CompoundTag();
                row.putInt("Member", e.getIntKey());
                row.put("Stack", e.getValue().save(registries));
                var event = conversions.get(e.getIntKey());
                if (event != null) row.putInt("Remaining", (int) (event.due - clock));
                rows.add(row);
            }
            tag.put("Warehouse", rows);
        }

        void read(CompoundTag tag, HolderLookup.Provider registries, int count, BitSet dead) {
            mountainCooldown = Math.clamp(tag.getInt("MountainCooldown"),0,200);
            for (var t : tag.getList("SphereReceipts",Tag.TAG_COMPOUND)) {
                var row = (CompoundTag)t;
                if (row.hasUUID("Operation") && row.hasUUID("Body"))
                    receipts.put(row.getUUID("Operation"),row.getUUID("Body"));
            }
            var rows = tag.getList("Warehouse", Tag.TAG_COMPOUND);
            if (rows.isEmpty()) return;
            for (int i = 0; i < Math.min(count, rows.size()); i++) {
                var row = rows.getCompound(i);
                int id = row.getInt("Member");
                if (!row.contains("Member", Tag.TAG_INT) || id < 0 || id >= count || dead.get(id)
                        || stacks.containsKey(id)) continue;
                var stack = ItemStack.parseOptional(registries, row.getCompound("Stack"));
                if (stack.isEmpty() || stack.getCount() > stack.getMaxStackSize()) continue;
                int duration = StormTransmutation.duration(stack);
                if (duration == 0 && !stack.is(Items.AMETHYST_BLOCK)) continue;
                if (duration > 0) {
                    int left = Math.clamp(row.getInt("Remaining"), 1, duration);
                    conversions.put(id, new Conversion(id, clock + left));
                }
                stacks.put(id, stack);
            }
        }
    }


    record Job(int member, int amount, boolean pickup) {}

    private final AllayStormData storm;
    private final Hands hands;
    private final StormMemberRegistry reserved;
    private final IntOpenHashSet changed = new IntOpenHashSet();
    private final Int2ObjectOpenHashMap<Job> jobs = new Int2ObjectOpenHashMap<>();
    private final PriorityQueue<Conversion> schedule = new PriorityQueue<>(
            Comparator.comparingLong(Conversion::due).thenComparingInt(Conversion::member));
    private final IntLinkedOpenHashSet full = new IntLinkedOpenHashSet();
    private final IntLinkedOpenHashSet partial = new IntLinkedOpenHashSet();
    private int available, pickups, materials;
    private boolean closed;

    StormWarehouse(AllayStormData storm, StormMemberRegistry reserved) {
        this.storm = storm;
        this.reserved = reserved;
        hands = storm.hands;
        schedule.addAll(hands.conversions.values());
        for (var entry : hands.stacks.int2ObjectEntrySet()) {
            int id = entry.getIntKey();
            reserved.hold(id);
            materials += entry.getValue().getCount();
            if (entry.getValue().is(Items.AMETHYST_BLOCK)) index(id);
        }
    }

    boolean owns(AllayStormData data) { return storm == data; }
    boolean holds(int id) { return hands.stacks.containsKey(id); }
    boolean hasSphereMaterials() { return materials >= StormSphere.CELLS.size(); }
    int materials() { return materials; }
    int available() { return available; }
    int count(int id) { return hands.stacks.getOrDefault(id, ItemStack.EMPTY).getCount(); }
    Map<UUID, UUID> receipts() { return hands.receipts; }

    String status() {
        return "warehouse " + hands.stacks.size() + " hands, " + hands.conversions.size()
                + " converting, " + available + " amethyst available";
    }

    private boolean live(int id) {
        return !closed && storm.active && id >= 0 && id < storm.count && !storm.dead.get(id);
    }

    private void schedule(int id, ItemStack stack) {
        var conversion = new Conversion(id, hands.clock + StormTransmutation.duration(stack));
        hands.conversions.put(id, conversion);
        schedule.add(conversion);
    }

    // Run before drill settlement. A newly received batch gets its full first tick.
    void tick() {
        if (closed || !storm.active) return;
        hands.clock++;
        while (!schedule.isEmpty() && schedule.peek().due <= hands.clock) {
            var event = schedule.remove();
            int id = event.member;
            if (hands.conversions.get(id) != event || !live(id)) continue;
            hands.conversions.remove(id);
            var next = StormTransmutation.advance(hands.stacks.get(id));
            hands.stacks.put(id, next);
            changed.add(id);
            if (next.is(Items.AMETHYST_BLOCK)) index(id);
            else schedule(id, next);
        }
        // Only unlocked amethyst is indexed. Both endpoints are O(1).
        for (int i = 0; i < MERGES_PER_TICK && partial.size() > 1; i++) {
            int to = partial.firstInt(), from = partial.lastInt();
            var dest = hands.stacks.get(to);
            var src = hands.stacks.get(from);
            int moved = Math.min(STACK_SIZE - dest.getCount(), src.getCount());
            dest.grow(moved);
            src.shrink(moved);
            if (dest.getCount() == STACK_SIZE) {
                partial.removeFirstInt();
                full.add(to);
            }
            if (src.isEmpty()) {
                partial.removeLastInt();
                clearHand(from);
            }
        }
    }

    private void index(int id) {
        int n = count(id);
        available += n;
        (n == STACK_SIZE ? full : partial).add(id);
    }

    private void unindex(int id) {
        if (full.remove(id) || partial.remove(id)) available -= count(id);
    }

    private void clearHand(int id) {
        hands.stacks.remove(id);
        reserved.drop(id);
        changed.add(id);
    }

    Job reservePickup(int id) {
        if (!live(id) || reserved.get(id) || holds(id) || jobs.containsKey(id)
                || hands.stacks.size() + pickups >= LIMIT) return null;
        var job = new Job(id, Items.COBBLESTONE.getDefaultMaxStackSize(), true);
        jobs.put(id, job);
        reserved.hold(id);
        pickups++;
        return job;
    }

    int receive(Job job, int amount) {
        if (!locked(job) || !job.pickup || amount <= 0) return 0;
        int received = Math.min(amount, job.amount);
        var stack = new ItemStack(Items.COBBLESTONE, received);
        jobs.remove(job.member);
        pickups--;
        hands.stacks.put(job.member, stack);
        materials += received;
        changed.add(job.member);
        schedule(job.member, stack);
        return received;
    }

    Job reserveAmethyst(int amount) {
        if (amount <= 0 || available == 0) return null;
        int id = full.isEmpty() ? -1 : full.firstInt();
        if (id < 0) {
            int largest = 0;
            for (var it = partial.iterator(); it.hasNext();) {
                int candidate = it.nextInt();
                int n = count(candidate);
                if (n > largest) {
                    id = candidate;
                    largest = n;
                }
            }
        }
        if (!live(id)) return null;
        unindex(id);
        var job = new Job(id, Math.min(amount, count(id)), false);
        jobs.put(id, job);
        return job;
    }

    boolean locked(Job job) {
        return job != null && jobs.get(job.member) == job && live(job.member);
    }

    void cancel(Job job) {
        if (job == null || jobs.get(job.member) != job) return;
        jobs.remove(job.member);
        if (job.pickup) {
            pickups--;
            reserved.drop(job.member);
        } else index(job.member);
    }

    void consume(Job job) {
        if (!locked(job) || job.pickup) throw new IllegalStateException();
        jobs.remove(job.member);
        debit(job.member, job.amount);
    }

    private void debit(int id, int amount) {
        var held = hands.stacks.get(id);
        held.shrink(amount);
        materials -= amount;
        if (held.isEmpty()) clearHand(id);
        else index(id);
    }

    void refund(Job job) {
        int id = job.member;
        if (holds(id)) {
            unindex(id);
            hands.stacks.get(id).grow(job.amount);
        } else {
            hands.stacks.put(id, new ItemStack(Items.AMETHYST_BLOCK, job.amount));
            reserved.hold(id);
            changed.add(id);
        }
        materials += job.amount;
        index(id);
    }

    // A plot can be saved before the matching attachment. Replay only an exact pre-debit snapshot.
    boolean reconcile(CompoundTag manifest, UUID body, long epoch) {
        if (!manifest.hasUUID("Operation")) return false;
        UUID op = manifest.getUUID("Operation");
        if (receipts().containsKey(op)) return body.equals(receipts().get(op));
        if (manifest.getLong("Epoch") != epoch) return true;
        int[] entries = manifest.getIntArray("Debits");
        if (entries.length % 3 != 0 || entries.length > StormSphere.SEATS.size()*3) return false;
        var seen = new IntOpenHashSet();
        int sum = 0;
        for (int i=0;i<entries.length;i+=3) {
            int id=entries[i], n=entries[i+2];
            var held = storm.hands.stacks.get(id);
            if (!seen.add(id) || !live(id) || jobs.containsKey(id) || held == null
                    || !held.is(Items.AMETHYST_BLOCK) || held.getCount()!=entries[i+1]
                    || n<=0 || n>held.getCount()) return false;
            sum += n;
        }
        if (sum != StormSphere.CELLS.size()) return false;
        for (int i=0;i<entries.length;i+=3) {
            int id=entries[i];
            unindex(id);
            debit(id, entries[i + 2]);
        }
        receipts().put(op,body);
        return true;
    }

    void appearances(StormIdentity identity, boolean snapshot, java.util.function.Consumer<StormCargo> send) {
        var ids = snapshot ? storm.hands.stacks.keySet() : changed;
        if (!snapshot && ids.isEmpty()) return;
        var it = ids.iterator();
        int remaining = ids.size();
        boolean reset = snapshot;
        do {
            int[] page = new int[Math.min(remaining, StormCargo.PAGE)];
            for (int i = 0; i < page.length; i++) {
                int member = it.nextInt();
                var held = storm.hands.stacks.get(member);
                page[i] = member << 4 | (held == null ? 0 : StormCargo.appearance(held.getItem()));
            }
            send.accept(new StormCargo(identity, reset, page));
            reset = false;
            remaining -= page.length;
        } while (remaining > 0);
        if (!snapshot) changed.clear();
    }

    boolean hasChanges() { return !changed.isEmpty(); }

    ItemStack retire(int id) {
        cancel(jobs.get(id));
        var held = hands.stacks.get(id);
        if (held == null) return ItemStack.EMPTY;
        unindex(id);
        hands.conversions.remove(id);
        materials -= held.getCount();
        clearHand(id);
        return held;
    }

    void close() {
        closed = true;
        for (int id : jobs.keySet().toIntArray()) cancel(jobs.get(id));
        for (int id : hands.stacks.keySet().toIntArray()) retire(id);
        schedule.clear();
    }
}
