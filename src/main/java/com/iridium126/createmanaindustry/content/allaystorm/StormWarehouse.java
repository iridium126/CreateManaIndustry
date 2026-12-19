package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import static net.minecraft.world.item.Items.*;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.IItemHandler;

/** Server thread only. Hands are durable, dispatch and all indexes are rebuilt on load. */
final class StormWarehouse {
    static final class Production {
        long ticks, cobble, withdrawn, blocks, processing, starved, blocked, waiting, dry, overloaded;
        @Override public String toString() {
            return String.format(java.util.Locale.ROOT,
                    "%d active ticks, %d cobble in, %d amethyst out, %.2f/min, %.2f/k cobble, processing %d, starved %d, blocked %d, waiting %d, dry %d, overloaded %d",
                    ticks,cobble,blocks,perMinute(),perThousand(),processing,starved,blocked,waiting,dry,overloaded);
        }
        double perMinute() { return 1200.0 * blocks / Math.max(1,ticks); }
        double perThousand() { return 1000.0 * blocks / Math.max(1,cobble); }
    }
    final Production production = new Production();
    boolean washer, accelerator, crusher;
    int pendingGlass, glassInProcess;

    void accountGlass(StormMachine machine) {
        accelerator=true;
        pendingGlass+=machine.previousOutput+machine.packedGlass;
        glassInProcess+=Math.clamp(machine.stats.cobble-machine.stats.withdrawn-machine.previousOutput,0,27*64+64);
    }

    int ironDeficit() {
        int batches = (total(GLASS) + basinGlass + pendingGlass + glassInProcess
                + total(SAND) + total(GRAVEL)) / 32;
        return Math.max(0, Math.max(accelerator ? 4 : 1, batches+1)
                - total(IRON_NUGGET) - basinIron);
    }

    int cobbleReserve() {
        return crusher && washer ? Math.clamp(ironDeficit()*8 - total(GRAVEL),0,256) : 0;
    }

    int backlog(StormMachine.Kind kind) {
        return switch (kind) {
            case CRUSH -> available(COBBLESTONE);
            case GLASS_LINE -> Math.max(0,available(COBBLESTONE)-cobbleReserve());
            case SMELT -> available(SAND);
            case WASH -> Math.min(available(GRAVEL),ironDeficit()*8);
            case MIX, MIST -> Math.min(available(GLASS)+pendingGlass,(total(IRON_NUGGET)+basinIron)*32);
        };
    }

    int basinIron, basinGlass;
    static final int LIMIT = 1024;

    static final class Hands {
        int mountainCooldown;
        final java.util.Map<UUID,UUID> receipts = new java.util.HashMap<>();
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
                // The normal pickup quota does not discard cargo rescued by departing crews.
                stacks.put(id, stack);
            }
        }
    }

    /** One endpoint incarnation. Replacing a machine invalidates its old generation. */
    record Port(UUID body, long generation, long position, int slot) {}
    record Job(int member, Port port, ItemStack example, int amount, boolean pickup) {}

    // Store an immutable sample, never a hand whose count can reach zero during a transfer.
    private record Key(ItemStack sample) {
        @Override public int hashCode() { return ItemStack.hashItemAndComponents(sample); }
        @Override public boolean equals(Object other) {
            return other instanceof Key k && ItemStack.isSameItemSameComponents(sample,k.sample);
        }
    }

    private static final class Partial {
        final IntLinkedOpenHashSet ids = new IntLinkedOpenHashSet(2);
    }

    private final LinkedHashSet<Partial> pending = new LinkedHashSet<>();
    private final class Stock {
        final HashMap<Key,Partial> partial = new HashMap<>();
        final IntOpenHashSet full = new IntOpenHashSet();
        int assigned, outbound, total;

        void add(int id, ItemStack stack) {
            if (stack.getCount()==stack.getMaxStackSize()) { full.add(id); return; }
            var group=partial.get(new Key(stack));
            if (group==null) partial.put(new Key(stack.copyWithCount(1)),group=new Partial());
            group.ids.add(id);
            if (group.ids.size()>=2) pending.add(group);
        }

        void remove(int id, ItemStack stack) {
            if (full.remove(id)) return;
            var key=new Key(stack);
            var group=partial.get(key);
            if (group==null || !group.ids.remove(id)) return;
            if (group.ids.size()<2) pending.remove(group);
            if (group.ids.isEmpty()) partial.remove(key);
        }

        int remainder(ItemStack sample, boolean largest) {
            var group=partial.get(new Key(sample));
            if (group==null) return -1;
            int best=-1, size=0;
            for (var it=group.ids.iterator(); it.hasNext();) {
                int id=it.nextInt();
                if (!live(id)) continue;
                if (!largest) return id;
                int n=count(id);
                if (n>size) { best=id; size=n; }
            }
            return best;
        }
    }

    // Called after saved projectile debits have been reconciled. Only unlocked hands are indexed.
    static final int MERGES_PER_TICK=16;
    void compact() {
        if (closed || !storm.active) return;
        for (int i=0;i<MERGES_PER_TICK && !pending.isEmpty();i++) {
            var group=pending.removeFirst();
            var ids=group.ids;
            int to=ids.firstInt(), from=ids.lastInt();
            if (!live(to) || !live(from)) continue;
            var hands=storm.hands.stacks;
            var dest=hands.get(to);
            var src=hands.get(from);
            var bucket=stock.get(dest.getItem());
            int moved=Math.min(src.getCount(),dest.getMaxStackSize()-dest.getCount());
            dest.grow(moved);
            src.shrink(moved);
            if (dest.getCount()==dest.getMaxStackSize()) {
                ids.removeFirstInt();
                bucket.full.add(to);
            }
            if (src.isEmpty()) {
                ids.removeLastInt();
                hands.remove(from);
                bucket.assigned--;
                reserved.clear(from);
                changed.add(from);
            }
            if (ids.isEmpty()) bucket.partial.remove(new Key(dest));
            else if (ids.size()>1) pending.add(group);
        }
    }

    private final AllayStormData storm;
    private boolean closed;
    private final IntOpenHashSet changed = new IntOpenHashSet();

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
    private final BitSet reserved;
    private final IdentityHashMap<Item, Stock> stock = new IdentityHashMap<>();
    private final Int2ObjectOpenHashMap<Job> jobs = new Int2ObjectOpenHashMap<>();

    StormWarehouse(AllayStormData storm, BitSet reserved) {
        this.storm = storm;
        this.reserved = reserved;
        for (var e : storm.hands.stacks.int2ObjectEntrySet()) {
            var stack = e.getValue();
            var bucket = stock.computeIfAbsent(stack.getItem(), ignored -> new Stock());
            bucket.assigned++;
            bucket.total += stack.getCount();
            bucket.add(e.getIntKey(),stack);
            reserved.set(e.getIntKey());
        }
    }

    boolean owns(AllayStormData data) { return storm == data; }

    static boolean inReach(Vec3 member, Vec3 target) {
        return member.distanceToSqr(target) <= 64;
    }

    int total(Item item) {
        var bucket = stock.get(item);
        return bucket == null ? 0 : bucket.total;
    }

    private boolean live(int id) {
        return !closed && storm.active && id >= 0 && id < storm.count && !storm.dead.get(id);
    }

    private int find(IntOpenHashSet ids, ItemStack sample) {
        for (var it = ids.iterator(); it.hasNext();) {
            int id = it.nextInt();
            if (live(id) && ItemStack.isSameItemSameComponents(sample, storm.hands.stacks.get(id))) return id;
        }
        return -1;
    }

    // A fallback must already be free (e.g. released by its drill ring).
    Job pickup(Port port, ItemStack offer, int fallback) {
        return pickup(port, offer, fallback, true);
    }

    Job pickup(Port port, ItemStack offer, int fallback, boolean merge) {
        if (offer.isEmpty() || !storm.active) return null;
        var bucket = stock.get(offer.getItem());
        int id = bucket == null || !merge ? -1 : bucket.remainder(offer,false);
        int room = offer.getMaxStackSize();
        if (id < 0) {
            if (!live(fallback) || reserved.get(fallback) || storm.hands.stacks.containsKey(fallback)
                    || jobs.containsKey(fallback) || bucket != null && bucket.assigned >= LIMIT) return null;
            id = fallback;
            reserved.set(id);
            if (bucket == null) stock.put(offer.getItem(), bucket = new Stock());
            bucket.assigned++;
        } else {
            bucket.remove(id,offer);
            bucket.outbound += storm.hands.stacks.get(id).getCount();
            room -= storm.hands.stacks.get(id).getCount();
        }
        var job = new Job(id, port, offer.copyWithCount(1), Math.min(room, offer.getCount()), true);
        jobs.put(id, job);
        return job;
    }

    Job delivery(Port port, ItemStack request) {
        if (request.isEmpty()) return null;
        var bucket = stock.get(request.getItem());
        if (bucket == null) return null;
        int id = find(bucket.full, request);
        if (id < 0) id = bucket.remainder(request,request.is(AMETHYST_BLOCK));
        if (id < 0) return null;
        var held = storm.hands.stacks.get(id);
        bucket.remove(id,held);
        bucket.outbound += held.getCount();
        var job = new Job(id, port, held.copyWithCount(1), Math.min(held.getCount(), request.getCount()), false);
        jobs.put(id, job);
        return job;
    }

    int count(int member) { return storm.hands.stacks.getOrDefault(member,ItemStack.EMPTY).getCount(); }
    java.util.Map<UUID,UUID> receipts() { return storm.hands.receipts; }

    /** Transfer real cargo directly to departing crew before their seats are released. */
    final class Recovery {
        private final int[] crew;
        private final IdentityHashMap<Item,Integer> partial=new IdentityHashMap<>();
        private int rank, free;
        Recovery(int[] members) { crew=members==null ? new int[0] : members; }

        int take(ItemStack stack) {
            int left=stack.getCount();
            while (left>0 && !closed && storm.active) {
                int id=partial.getOrDefault(stack.getItem(),-1);
                if (id>=0 && !ItemStack.isSameItemSameComponents(stack,storm.hands.stacks.get(id))) id=-1;
                while (id<0 && rank<crew.length) {
                    int candidate=crew[rank++];
                    if (live(candidate) && !holds(candidate) && !jobs.containsKey(candidate)) id=candidate;
                }
                // Crew may already be gone on a restored flight or a second impact sweep.
                if (id<0) {
                    var bucket=stock.get(stack.getItem());
                    if (bucket!=null) id=bucket.remainder(stack,false);
                }
                while (id<0 && (free=reserved.nextClearBit(free))<storm.count) {
                    int candidate=free++;
                    if (live(candidate) && !holds(candidate) && !jobs.containsKey(candidate)) id=candidate;
                }
                if (id<0) break;
                int room=stack.getMaxStackSize()-(holds(id) ? storm.hands.stacks.get(id).getCount() : 0);
                if (room<=0) break;
                int n=Math.min(left,room);
                refund(new Job(id,null,stack,n,true));
                if (n<room) partial.put(stack.getItem(),id);
                else partial.remove(stack.getItem());
                left-=n;
            }
            return stack.getCount()-left;
        }
    }

    void refund(Job job) {
        var held = storm.hands.stacks.get(job.member);
        var bucket = stock.computeIfAbsent(job.example.getItem(), ignored -> new Stock());
        if (held == null) {
            held = job.example.copyWithCount(job.amount);
            storm.hands.stacks.put(job.member,held);
            reserved.set(job.member);
            changed.add(job.member);
            bucket.assigned++;
        } else {
            bucket.remove(job.member,held);
            held.grow(job.amount);
        }
        bucket.total += job.amount;
        bucket.add(job.member,held);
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
                    || !held.is(AMETHYST_BLOCK) || held.getCount()!=entries[i+1]
                    || n<=0 || n>held.getCount()) return false;
            sum += n;
        }
        if (sum != StormSphere.CELLS.size()) return false;
        for (int i=0;i<entries.length;i+=3) {
            int id=entries[i];
            var held = storm.hands.stacks.get(id);
            var job = new Job(id,new Port(op,0,0,-1),held.copyWithCount(1),entries[i+2],false);
            stock.get(held.getItem()).remove(id,held);
            stock.get(held.getItem()).outbound += held.getCount();
            jobs.put(id,job);
            consume(job,job.amount);
        }
        receipts().put(op,body);
        return true;
    }

    boolean holds(int id) { return storm.hands.stacks.containsKey(id); }

    boolean locked(Job job) {
        if (!valid(job, job.port)) return false;
        var held = storm.hands.stacks.get(job.member);
        return job.pickup || held != null && held.getCount() >= job.amount
                && ItemStack.isSameItemSameComponents(held,job.example);
    }

    void consume(Job job, int amount) {
        if (job.pickup || amount <= 0 || amount > job.amount || !locked(job)) throw new IllegalStateException();
        var held = storm.hands.stacks.get(job.member);
        stock.get(job.example.getItem()).outbound -= amount;
        held.shrink(amount);
        stock.get(job.example.getItem()).total -= amount;
        if (held.isEmpty()) {
            storm.hands.stacks.remove(job.member);
            changed.add(job.member);
        }
        cancel(job);
    }

    int available(Item item) {
        var bucket = stock.get(item);
        if (bucket == null) return 0;
        return bucket.total - bucket.outbound;
    }

    private boolean valid(Job job, Port actual) {
        return job != null && jobs.get(job.member) == job && live(job.member) && job.port.equals(actual);
    }

    /** Only call after the caller resolves the current port in this storm. Never credit simulation. */
    int interact(Job job, Port actual, IItemHandler handler, Vec3 member, Vec3 target) {
        if (!valid(job, actual) || !inReach(member, target) || actual.slot < 0 || actual.slot >= handler.getSlots())
            return 0;
        if (job.pickup) {
            var preview = handler.extractItem(actual.slot, job.amount, true);
            if (preview.isEmpty() || !ItemStack.isSameItemSameComponents(job.example, preview)) {
                cancel(job);
                return 0;
            }
            var taken = handler.extractItem(actual.slot, Math.min(job.amount, preview.getCount()), false);
            if (taken.isEmpty()) {
                cancel(job);
                return 0;
            }
            return receive(job, actual, taken);
        }
        var rest = handler.insertItem(actual.slot, job.example.copyWithCount(job.amount), false);
        int moved = job.amount - rest.getCount();
        if (moved > 0) consume(job,moved);
        else cancel(job);
        return moved;
    }

    /** Accept up to the reservation from a real drop. Caller retains any excess. */
    int receive(Job job, Port actual, ItemStack offered) {
        if (!valid(job, actual) || !job.pickup || offered.isEmpty()
                || !ItemStack.isSameItemSameComponents(job.example, offered)) return 0;
        int moved = Math.min(job.amount, offered.getCount());
        var held = storm.hands.stacks.get(job.member);
        if (held == null) {
            storm.hands.stacks.put(job.member, offered.copyWithCount(moved));
            changed.add(job.member);
        } else held.grow(moved);
        stock.get(offered.getItem()).total += moved;
        stock.get(offered.getItem()).outbound += moved;
        cancel(job);
        return moved;
    }

    void cancel(Job job) {
        if (job == null || jobs.get(job.member) != job) return;
        jobs.remove(job.member);
        var bucket = stock.get(job.example.getItem());
        var held = storm.hands.stacks.get(job.member);
        if (held != null) {
            bucket.outbound -= held.getCount();
            bucket.add(job.member,held);
        }
        else {
            reserved.clear(job.member);
            if (--bucket.assigned == 0) stock.remove(job.example.getItem());
        }
    }

    ItemStack retire(int member) {
        cancel(jobs.get(member));
        var held = storm.hands.stacks.remove(member);
        if (held == null) return ItemStack.EMPTY;
        changed.add(member);
        var bucket = stock.get(held.getItem());
        bucket.remove(member,held);
        bucket.total -= held.getCount();
        if (--bucket.assigned == 0) stock.remove(held.getItem());
        reserved.clear(member);
        return held;
    }

    void close() {
        closed = true;
        for (int member : jobs.keySet().toIntArray()) cancel(jobs.get(member));
        for (int member : storm.hands.stacks.keySet().toIntArray()) retire(member);
    }
}
