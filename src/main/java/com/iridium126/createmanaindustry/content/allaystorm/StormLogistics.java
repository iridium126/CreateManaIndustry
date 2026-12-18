package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.fluids.mist.MistFieldStore;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import java.util.*;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import static net.minecraft.world.item.Items.*;
import static com.iridium126.createmanaindustry.content.allaystorm.StormMachine.Kind.*;

/** One scheduler per plot. Jobs keep a port identity, never a cached capability. */
final class StormLogistics {
    private final StormFactory factory;
    private final List<Trip> trips = new ArrayList<>();
    private final Map<StormMachine, Line> lines = new IdentityHashMap<>();
    private static final ResourceLocation MEDIA = ResourceLocation.fromNamespaceAndPath("createmanaindustry","liquid_media");
    private boolean wake = true;
    private long clock;
    private AllayStormData storm;
    private StormWarehouse stock;
    private BitSet reserved;
    private StormMemberReturns.Release release;

    StormLogistics(StormFactory factory) { this.factory = factory; }

    private static final class Line {
        long last, since, batch, tail;
        int latency = 20, cycle = 80;
        boolean gravelFirst = true;
    }

    void wake() { wake = true; }

    private IItemHandler handler(StormMachine m, boolean pickup) {
        var p = pickup ? m.output : m.input;
        if (!factory.level.isLoaded(p)) return null;
        if (m.kind == MIX) {
            if (!(factory.level.getBlockEntity(p) instanceof BasinBlockEntity basin)) return null;
            return pickup ? basin.getOutputInventory() : basin.getInputInventory();
        }
        return factory.level.getCapability(Capabilities.ItemHandler.BLOCK,p,Direction.UP);
    }

    void tick(AllayStormData data, StormWarehouse inventory, BitSet exclusions, StormMemberReturns.Release returns,
              Predicate<StormArrival.Dispatch> send) {
        clock++;
        if (!wake && (clock + factory.body.id().hashCode()) % 5 != 0) return;
        wake = false;
        storm = data;
        stock = inventory;
        reserved = exclusions;
        release = returns;
        lines.keySet().retainAll(factory.machines);
        var order = new ArrayList<StormMachine>();
        for (var m : factory.machines) if (m.output != null) {
            lines.computeIfAbsent(m,k -> new Line());
            order.add(m);
        }
        order.sort(Comparator.comparingLong(m -> lines.get(m).last));
        int budget = 4;
        for (var m : order) {
            var out = handler(m,true);
            var in = handler(m,false);
            if (in == null || out == null) continue;
            if (m.kind == MIX) {
                m.nuggets = m.glass = 0;
                for (int i=0;i<in.getSlots();i++) {
                    var stack = in.getStackInSlot(i);
                    if (stack.is(IRON_NUGGET)) m.nuggets += stack.getCount();
                    if (stack.is(GLASS)) m.glass += stack.getCount();
                }
            }
            Line line = lines.get(m);
            int best = -1, amount = 0;
            int used = 0;
            for (int i=0;i<out.getSlots();i++) {
                var s = out.getStackInSlot(i);
                if (s.isEmpty()) continue;
                used++;
                if (!product(m,s) || busy(m,true,i)) continue;
                if (s.getCount() > amount) { best=i; amount=s.getCount(); }
            }
            boolean empty = used == 0;
            if (m.fan() && empty) line.batch = 0; // Includes a zero-yield wash.
            if (best >= 0 && line.batch > 0) {
                line.cycle = (int)((3L*line.cycle + clock-line.batch)/4);
                line.batch = 0;
            }
            boolean blocked = m.fan() ? best >= 0 : used >= out.getSlots()-1;
            var stats = stock.production;
            long elapsed = line.since == 0 ? 1 : clock-line.since;
            line.since = clock;
            if (m.overloaded) stats.overloaded += elapsed;
            else if (blocked) stats.blocked += elapsed;
            else if (m.kind == MIX && !MistFieldStore.hasMatchingMist(factory.level,m.input,MEDIA,.1))
                stats.dry += elapsed;
            else if (processing(m,in)) stats.processing += elapsed;
            else if (!supplied(m,in)) stats.starved += elapsed;
            if (trips.stream().anyMatch(t -> t.machine == m)) stats.waiting += elapsed;
            if (best < 0) line.tail = clock;
            else if (budget > 0 && (blocked || amount >= out.getStackInSlot(best).getMaxStackSize()
                    || clock-line.tail >= Math.clamp(line.cycle-line.latency,5,20))
                    && schedule(m,true,best,out.getStackInSlot(best),send)) {
                budget--;
                line.last = clock;
            }
        }
        for (var m : order) {
            if (budget <= 0 || trips.size() >= 32) break;
            var in = handler(m,false);
            if (in == null) continue;
            Line line = lines.get(m);
            Item first = switch(m.kind) {
                case MIX -> GLASS;
                case CRUSH -> line.gravelFirst ? GRAVEL : COBBLESTONE;
                case SMELT -> SAND;
                default -> GRAVEL;
            };
            Item second = m.kind == MIX ? IRON_NUGGET : m.kind == CRUSH ? (first == GRAVEL ? COBBLESTONE : GRAVEL) : null;
            if (feed(m,in,first,send) || second != null && feed(m,in,second,send)) {
                budget--;
                line.last = clock;
            }
        }
    }

    private boolean processing(StormMachine m,IItemHandler in) {
        if (m.kind == MIX) return factory.level.getBlockEntity(m.input.above(2))
                instanceof com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlockEntity mixer
                && mixer.running && mixer.getSpeed()!=0;
        if (m.kind == CRUSH) return factory.level.getBlockEntity(m.controller)
                instanceof com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity crusher
                && crusher.crushingspeed!=0 && crusher.inventory.remainingTime>0;
        return in.getStackInSlot(0).is(m.kind==SMELT ? SAND : GRAVEL)
                && factory.level.getBlockEntity(m.p(0,1,2)) instanceof com.simibubi.create.content.kinetics.fan.EncasedFanBlockEntity fan
                && fan.getSpeed()!=0;
    }

    private static boolean supplied(StormMachine m, IItemHandler h) {
        int glass = 0;
        boolean iron = false;
        for (int i=0;i<h.getSlots();i++) {
            var s=h.getStackInSlot(i);
            if (s.isEmpty()) continue;
            if (m.kind != MIX) return true;
            if (s.is(GLASS)) glass+=s.getCount();
            if (s.is(IRON_NUGGET)) iron=true;
        }
        return glass >= 32 && iron;
    }

    private static boolean product(StormMachine m, ItemStack stack) {
        return switch (m.kind) {
            case WASH -> stack.is(IRON_NUGGET) || stack.is(FLINT);
            case SMELT -> stack.is(GLASS);
            case MIX -> stack.is(AMETHYST_BLOCK);
            case CRUSH -> stack.is(GRAVEL) || stack.is(SAND) || stack.is(CLAY_BALL) || stack.is(FLINT);
            default -> false;
        };
    }

    private boolean busy(StormMachine m, boolean pickup, int slot) {
        for (var t : trips) if (t.machine == m && (m.fan() || t.job.pickup() == pickup
                && t.job.port().slot() == slot)) return true;
        return false;
    }

    private boolean feed(StormMachine m, IItemHandler in, Item item, Predicate<StormArrival.Dispatch> send) {
        int count = stock.available(item);
        if (count == 0) return false;
        if (item == GRAVEL) {
            // Reserve a wash batch only against actual nuggets, never expected drops.
            int need = 1 + (stock.total(GLASS)+stock.basinGlass+stock.total(SAND)+count)/32
                    - stock.total(IRON_NUGGET) - stock.basinIron;
            if (m.kind == WASH) {
                if (need <= 0) return false;
                count = Math.min(count,need*8);
                if (stock.available(GRAVEL) >= 32 && stock.available(GRAVEL) < 40 && stock.total(GLASS)+stock.basinGlass<32)
                    count = Math.min(count,stock.available(GRAVEL)-32);
                if (count == 0) return false;
            } else if (need > 0 && stock.washer && count > 1) count -= Math.min(count/2,need*8);
        }
        if (m.fan()) {
            if (busy(m,false,0)) return false;
            for (int i=0;i<in.getSlots();i++) if (!in.getStackInSlot(i).isEmpty()) return false;
        }
        int used = 0, first = -1, partial = -1;
        for (int i=0;i<in.getSlots();i++) {
            var s = in.getStackInSlot(i);
            if (s.is(item)) used++;
            if (busy(m,false,i)) continue;
            if (s.isEmpty() && first < 0) first = i;
            if (s.is(item) && s.getCount() < s.getMaxStackSize() && partial < 0) partial = i;
        }
        for (var t : trips) if (t.machine == m && !t.job.pickup() && t.job.example().is(item)
                && in.getStackInSlot(t.job.port().slot()).isEmpty()) used++;
        int limit = m.fan() ? 1 : in.getSlots()/2;
        if (used >= limit && partial < 0) return false;
        // Do not refill the head stack of a live chute. Let the next material reach slot zero.
        if (m.kind == CRUSH && partial >= 0 && (used >= 2 || stock.available(item == GRAVEL ? COBBLESTONE : GRAVEL)>0))
            partial = -1;
        int slot = m.fan() ? 0 : partial >= 0 ? partial : used < limit ? first : -1;
        if (slot < 0) return false;
        // Create pulls the lowest eligible slot. Let queued gravel drain before
        // inserting cobble back in front of it, even with an unlimited cobble reserve.
        if (m.kind == CRUSH && item == COBBLESTONE && lines.get(m).gravelFirst) {
            for (int i=slot+1;i<in.getSlots();i++) if (in.getStackInSlot(i).is(GRAVEL)) {
                while (slot <= i || slot < in.getSlots() && (!in.getStackInSlot(slot).isEmpty() || busy(m,false,slot))) slot++;
                if (slot>=in.getSlots() || used>=limit) return false;
                break;
            }
        }
        int n = Math.min(count,item.getDefaultMaxStackSize());
        var request = new ItemStack(item,n);
        n -= in.insertItem(slot,request,true).getCount();
        if (n <= 0 || !schedule(m,false,slot,request.copyWithCount(n),send)) return false;
        if (m.kind == CRUSH) lines.get(m).gravelFirst = item != GRAVEL;
        return true;
    }

    private boolean schedule(StormMachine m, boolean pickup, int slot, ItemStack example,
                             Predicate<StormArrival.Dispatch> send) {
        var p = pickup ? m.output : m.input;
        var port = new StormWarehouse.Port(factory.body.id(),m.generation,p.asLong(),slot);
        var job = reserve(port,example,pickup);
        if (job == null) return false;
        var trip = new Trip(m,job);
        var seat = m.fan() ? p.above() : p.relative(m.rotation.rotate(Direction.NORTH));
        var task = new StormArrival.Dispatch(job.member(),StormArrival.Role.STORAGE,
                factory.local(p),factory.local(seat),trip);
        if (!send.test(task)) { stock.cancel(job); return false; }
        trips.add(trip);
        return true;
    }

    private StormWarehouse.Job reserve(StormWarehouse.Port port, ItemStack sample, boolean pickup) {
        if (!pickup) return stock.delivery(port,sample);
        var ids = StormAttackMembers.selectExact(storm.count,storm.dead,reserved,1,(int)(port.position()^clock));
        return stock.pickup(port,sample,ids.length == 0 ? -1 : ids[0]);
    }

    private final class Trip implements StormArrival.Work {
        final StormMachine machine;
        StormWarehouse.Job job;
        long start = clock;
        Trip(StormMachine machine, StormWarehouse.Job job) { this.machine = machine; this.job = job; }

        public boolean valid() {
            return factory.machines.contains(machine) && !factory.body.removed()
                    && machine.generation == job.port().generation() && stock.locked(job);
        }

        public int replacement(int expired) {
            var next = reserve(job.port(),job.example().copyWithCount(job.amount()),job.pickup());
            if (next == null) return -1;
            free();
            job = next;
            start = clock;
            return next.member();
        }

        private void free() {
            stock.cancel(job);
            if (!stock.holds(job.member()) && !storm.dead.get(job.member()) && !factory.body.removed())
                release.accept(job.member(),factory.body.position(),2);
        }

        public void finish(StormArrival.Result result, int member, Vec3 seat, Vec3 port) {
            trips.remove(this);
            wake();
            try {
                if (result != StormArrival.Result.ARRIVED || !valid() || !machine.intact(factory.level)) return;
                var handler = handler(machine,job.pickup());
                if (handler == null || job.port().slot() >= handler.getSlots()) return;
                if (!job.pickup() && !allows(handler,job,machine.fan())) return;
                int n = stock.interact(job,job.port(),handler,seat,port);
                if (n <= 0) return;
                var line = lines.get(machine);
                line.latency = (int)((line.latency*3L+clock-start)/4);
                if (job.pickup()) {
                    if (job.example().is(AMETHYST_BLOCK)) stock.production.blocks += n;
                    discard(FLINT,port);
                    discard(CLAY_BALL,port);
                } else {
                    if (job.example().is(COBBLESTONE)) stock.production.cobble += n;
                    if (line.batch == 0) line.batch = clock;
                }
            } finally { free(); }
        }
    }

    static boolean allows(IItemHandler h, StormWarehouse.Job job, boolean depot) {
        int used = 0;
        for (int i=0;i<h.getSlots();i++) {
            var s=h.getStackInSlot(i);
            if (depot && !s.isEmpty()) return false;
            if (s.is(job.example().getItem())) used++;
        }
        return depot || used < h.getSlots()/2 || h.getStackInSlot(job.port().slot()).is(job.example().getItem());
    }

    void discard(Item item, Vec3 port) {
        int size = item.getDefaultMaxStackSize();
        if (stock.total(item) < size) return;
        var key = new StormWarehouse.Port(factory.body.id(),0,0,-1);
        while (stock.available(item) >= size) {
            var parts = new ArrayList<StormWarehouse.Job>();
            int left = size;
            while (left > 0) {
                var part = stock.delivery(key,new ItemStack(item,left));
                if (part == null) break;
                parts.add(part);
                left -= part.amount();
            }
            var drop = new ItemEntity(factory.level,port.x,port.y,port.z,new ItemStack(item,size));
            drop.setDefaultPickUpDelay();
            if (left != 0 || !factory.level.addFreshEntity(drop)) {
                parts.forEach(stock::cancel);
                return;
            }
            for (var part : parts) stock.consume(part,part.amount());
        }
    }
}
