package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Link;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Leg;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Parcel;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity;
import com.simibubi.create.content.logistics.box.PackageItem;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED;
import com.simibubi.create.content.logistics.packagePort.frogport.FrogportBlockEntity;
import com.simibubi.create.content.logistics.packager.PackagerBlockEntity;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.network.PacketDistributor;

import static com.iridium126.createmanaindustry.content.allaystorm.StormMachine.Kind.*;

/** The source owns each real package until the receiving frogport takes the whole stack. */
final class StormChain {
    private final Map<StormMachine,End> ends = new LinkedHashMap<>();
    private final Set<UUID> viewers = new HashSet<>();
    private final List<Edge> removed = new ArrayList<>();
    private final List<Edge> edges = new ArrayList<>();
    private final List<Flight> flights = new ArrayList<>();
    private final Set<StormFactory> relays = new HashSet<>();

    boolean relays(StormFactory factory) { return relays.contains(factory); }
    private boolean rebuild;
    private long frame;
    int delivered;
    private int serial;

    private static final class End {
        final StormFactory factory;
        final StormMachine machine;
        final BlockPos port, wheel, offset;
        final boolean source;
        final List<Path> paths=new ArrayList<>();
        long seen, busyUntil;
        int rpm, booked;
        FrogportBlockEntity frog;
        PackagerBlockEntity packer;

        End(StormFactory factory, StormMachine m) {
            this.factory=factory;
            machine=m;
            source=m.kind==GLASS_LINE;
            port=source ? m.p(1,1,5) : m.p(-1,2,-1);
            wheel=source ? m.p(4,5,5) : m.p(-1,4,-1);
            offset=wheel.subtract(factory.body.plotAnchor());
        }

        int speed() {
            var level=factory.level;
            frog=null;
            packer=null;
            if (factory.body.removed() || !level.isLoaded(port)) return 0;
            if (level.getBlockEntity(port.below()) instanceof PackagerBlockEntity p) packer=p;
            if (level.getBlockEntity(port) instanceof FrogportBlockEntity f) frog=f;
            if (packer==null || frog==null || factory.body.impact!=null || machine.overloaded
                    || !level.isLoaded(wheel) || !(level.getBlockEntity(wheel) instanceof ChainConveyorBlockEntity chain)
                    || frog.acceptsPackages || frog.target!=null) return 0;
            return (int)chain.getSpeed();
        }

        Vec3 position() { return factory.body.transform(Vec3.atCenterOf(wheel)); }
        IItemHandler items() { return factory.logistics.handler(machine,source); }

        Vec3 hook(float angle) {
            double r=Math.toRadians(angle);
            return factory.body.transform(Vec3.atBottomCenterOf(wheel).add(1.25*Math.sin(r),.375,1.25*Math.cos(r)));
        }

        float portAngle() {
            return (float)Math.toDegrees(Math.atan2(port.getX()-wheel.getX(),port.getZ()-wheel.getZ()));
        }

        int freeSlot() {
            for (int i=0;i<frog.inventory.getSlots();i++) if (frog.inventory.getStackInSlot(i).isEmpty()) return i;
            return -1;
        }

        // BasinInventory permits one stack per item and component set. Avoid rebuilding
        // a package handler on every retry when that stack is already full.
        private static boolean canFeed(ItemStack box,IItemHandler basin) {
            if (basin==null) return false;
            var contents=box.get(com.simibubi.create.AllDataComponents.PACKAGE_CONTENTS);
            if (contents==null) return false;
            for (var stack : contents.nonEmptyItems()) {
                if (!stack.is(Items.GLASS) && !stack.is(Items.IRON_NUGGET)) continue;
                boolean room=true;
                for (int i=0;i<basin.getSlots();i++) {
                    var held=basin.getStackInSlot(i);
                    if (ItemStack.isSameItemSameComponents(stack,held)) {
                        room=held.getCount()<held.getMaxStackSize();
                        break;
                    }
                }
                if (room) return true;
            }
            return false;
        }

        // The receiving port owns the sealed box even if the basin is full or the link disappears.
        void feed() {
            if (frog==null || frog.isRemoved() || frog.target!=null || frog.acceptsPackages) return;
            var inv=frog.inventory;
            int buffered=0;
            IItemHandler basin=null;
            for (int i=0;i<inv.getSlots();i++) {
                var box=inv.getStackInSlot(i);
                if (box.isEmpty()) continue;
                if (basin==null) basin=items();
                var rest=canFeed(box,basin) ? unpack(box,basin,true) : box;
                if (rest!=box) {
                    inv.setStackInSlot(i,rest);
                    factory.logistics.wake();
                }
                buffered+=glass(rest);
            }
            machine.bufferedGlass=buffered;
        }

        void power(boolean on) {
            if (!source || factory.body.removed()) return;
            var level=factory.level;
            var lever=machine.p(2,0,5);
            if (!level.isLoaded(lever)) return;
            var state=level.getBlockState(lever);
            if (state.is(net.minecraft.world.level.block.Blocks.LEVER) && state.getValue(POWERED)!=on)
                level.setBlockAndUpdate(lever,state.setValue(POWERED,on));
            if (packer!=null && !packer.isRemoved()) packer.redstonePowered=on;
        }

        void disconnect() {
            machine.linked=machine.linkedInput=false;
            machine.bufferedGlass=machine.incomingGlass=machine.parcels=0;
            paths.clear();
            power(false);
            if (source && !factory.body.removed() && factory.level.isLoaded(port)) drain();
            factory.logistics.wake();
        }

        // Packets stay in real block inventories until accepted, including during unload.
        void drain() {
            var barrel=items();
            if (barrel==null) return;
            if (packer!=null && !packer.isRemoved() && !packer.heldBox.isEmpty()) {
                var rest=unpack(packer.heldBox,barrel,false);
                if (rest!=packer.heldBox) packer.inventory.setStackInSlot(0,rest);
            }
            if (frog!=null && !frog.isRemoved()) {
                for (int i=0;i<frog.inventory.getSlots();i++) {
                    var box=frog.inventory.getStackInSlot(i);
                    if (box.isEmpty()) continue;
                    var rest=unpack(box,barrel,false);
                    if (rest!=box) frog.inventory.setStackInSlot(i,rest);
                }
            }
            machine.packedGlass=0;
        }
    }

    static boolean configure(StormFactory factory, StormMachine machine) {
        if (machine.kind!=GLASS_LINE && machine.kind!=MIX) return true;
        var end=new End(factory,machine);
        if (!factory.body.owns(end.wheel) || !factory.body.owns(end.port)
                || !(factory.level.getBlockEntity(end.port) instanceof FrogportBlockEntity frog)
                || !(factory.level.getBlockEntity(end.wheel) instanceof ChainConveyorBlockEntity)) return false;
        // A native target would independently export these same boxes into Create's local wheel.
        // Disable native automation on both ports. A receiving frog can hold sealed
        // non-recipe cargo without its local packager forcing it into the basin.
        frog.acceptsPackages=false;
        frog.target=null;
        frog.notifyUpdate();
        return true;
    }

    void begin() { frame++; }

    void offer(StormFactory factory,StormMachine m) {
        if (m.kind!=GLASS_LINE && m.kind!=MIX) return;
        End end=ends.get(m);
        if (end==null) {
            ends.put(m,end=new End(factory,m));
            rebuild=true;
        }
        end.seen=frame;
        var old=end.frog;
        int speed=end.speed();
        if (end.rpm!=speed || end.frog!=old) rebuild=true;
        end.rpm=speed;
    }

    private record Path(End sink,List<Edge> steps,double distance) {}
    private static final class Edge {
        final End a,b;
        final int speed;
        final List<Parcel> boxes=new ArrayList<>();
        boolean dirty=true;
        Edge(End a,End b) {
            this.a=a;
            this.b=b;
            speed=Integer.signum(a.rpm)*Math.min(Math.abs(a.rpm),Math.abs(b.rpm));
        }
        Link message(StormIdentity identity,int rpm) {
            return new Link(identity,a.factory.body.id(),a.offset,b.factory.body.id(),b.offset,rpm,List.copyOf(boxes));
        }
    }

    private void connect() {
        for (var edge : edges) {
            edge.boxes.clear();
            removed.add(edge);
        }
        edges.clear();
        flights.clear();
        relays.clear();
        var nodes=new ArrayList<>(ends.values());
        var graph=new StormRoutes(nodes.stream().map(e ->
                new StormRoutes.Wheel(e.factory.body.id(),e.position(),e.rpm)).toList());
        Edge[][] wires=new Edge[nodes.size()][nodes.size()];
        for (var e : graph.edges) {
            var edge=new Edge(nodes.get(e.a()),nodes.get(e.b()));
            wires[e.a()][e.b()]=wires[e.b()][e.a()]=edge;
            edges.add(edge);
        }
        for (var e : nodes) {
            e.paths.clear();
            e.booked=0;
            e.machine.linkedInput=false;
            e.machine.incomingGlass=e.machine.parcels=e.machine.packedGlass=0;
        }
        for (int i=0;i<nodes.size();i++) {
            var a=nodes.get(i);
            if (!a.source) continue;
            for (int j=0;j<nodes.size();j++) {
                var b=nodes.get(j);
                if (b.source || graph.next(i,j)<0 || a.factory.body.id().equals(b.factory.body.id())) continue;
                var path=new ArrayList<Edge>();
                double cost=0;
                for (int at=i;at!=j;) {
                    if (at!=i) relays.add(nodes.get(at).factory);
                    int next=graph.next(at,j);
                    var edge=wires[at][next];
                    path.add(edge);
                    cost+=edge.a.position().distanceTo(edge.b.position());
                    at=next;
                }
                a.paths.add(new Path(b,path,cost));
                b.machine.linkedInput=true;
            }
            a.machine.linked=!a.paths.isEmpty();
            a.power(a.machine.linked);
            a.factory.logistics.wake();
        }
        rebuild=false;
    }

    void tick(long now) {
        for (var it=ends.values().iterator();it.hasNext();) {
            var e=it.next();
            if (e.seen==frame) continue;
            e.disconnect();
            it.remove();
            rebuild=true;
        }
        boolean changed=rebuild;
        if (changed) connect();
        // Drain before new catches so a busy port cannot starve its own basin.
        for (var end : ends.values()) if (!end.source && now>=end.busyUntil
                && (changed || now%5==0 || now==end.busyUntil)) end.feed();
        for (var it=flights.iterator();it.hasNext();) {
            var f=it.next();
            if (f.advance(now)) {
                f.remove();
                it.remove();
            }
        }
        for (var a : ends.values()) if (a.source) {
            if (!a.machine.linked) {
                if (changed || now%5==0) a.drain();
                continue;
            }
            if (now%20==0) a.power(true);
            if (now<a.busyUntil || a.machine.parcels>=4 || flights.size()>=128) continue;
            if (!changed && a.packer.heldBox.isEmpty() && now%5!=0) continue;
            var inv=a.frog.inventory;
            int empty=-1;
            for (int i=0;i<inv.getSlots();i++) {
                var box=inv.getStackInSlot(i);
                if ((a.booked & 1<<i)!=0) continue;
                if (box.isEmpty()) {
                    if (empty<0) empty=i;
                    continue;
                }
                if (send(a,i,box,now)) { empty=-1; break; }
            }
            if (empty<0 || a.packer.heldBox.isEmpty() || a.packer.animationTicks!=0) continue;
            // Leave a completed box on the tray to stop automatic repacking under backpressure.
            boolean room=false;
            for (var path : a.paths) if (path.sink.machine.glass+path.sink.machine.bufferedGlass+path.sink.machine.incomingGlass<64) { room=true; break; }
            if (!room) continue;
            var box=a.packer.inventory.extractItem(0,1,false);
            if (box.isEmpty()) continue;
            inv.setStackInSlot(empty,box);
            a.machine.withdrew(glass(box));
            send(a,empty,box,now);
        }
    }

    private boolean send(End a,int slot,ItemStack box,long now) {
        if (!PackageItem.isPackage(box)) return false;
        Path best=null;
        double score=Double.MAX_VALUE;
        for (var p : a.paths) {
            var m=p.sink.machine;
            double load=p.distance+(m.glass+m.bufferedGlass+m.incomingGlass)*4.0;
            if (load<score) { best=p; score=load; }
        }
        if (best==null) return false;
        flights.add(new Flight(a,slot,box,best,now));
        return true;
    }

    private static int glass(ItemStack box) {
        if (!PackageItem.isPackage(box)) return 0;
        var contents=box.get(com.simibubi.create.AllDataComponents.PACKAGE_CONTENTS);
        if (contents==null) return 0;
        int n=0;
        for (var stack : contents.nonEmptyItems()) if (stack.is(Items.GLASS)) n+=stack.getCount();
        return n;
    }

    /** Only the accepted portion leaves the box. Preserve address, order and package style. */
    static ItemStack unpack(ItemStack box,IItemHandler target,boolean mixer) {
        if (!PackageItem.isPackage(box) || target==null) return box;
        var contents=PackageItem.getContents(box);
        boolean changed=false,empty=true;
        for (int i=0;i<contents.getSlots();i++) {
            var stack=contents.getStackInSlot(i);
            if (stack.isEmpty()) continue;
            if (mixer && !stack.is(Items.GLASS) && !stack.is(Items.IRON_NUGGET)) { empty=false; continue; }
            var rest=net.neoforged.neoforge.items.ItemHandlerHelper.insertItemStacked(target,stack,false);
            if (rest.getCount()!=stack.getCount()) {
                changed=true;
                contents.setStackInSlot(i,rest);
            }
            empty &= rest.isEmpty();
        }
        if (!changed) return box;
        if (empty) return ItemStack.EMPTY;
        var result=box.copy();
        result.set(com.simibubi.create.AllDataComponents.PACKAGE_CONTENTS,
                com.simibubi.create.foundation.item.ItemHelper.containerContentsFromHandler(contents));
        return result;
    }

    private final class Flight {
        final End source;
        final int slot;
        final Path path;
        final ItemStack box;
        final int id=++serial;
        int count,step;
        long due;
        Edge edge;
        Parcel visual;

        Flight(End a,int slot,ItemStack box,Path p,long now) {
            source=a;
            this.slot=slot;
            this.box=box;
            path=p;
            count=glass(box);
            a.booked|=1<<slot;
            a.machine.parcels++;
            a.machine.packedGlass+=count;
            p.sink.machine.incomingGlass+=count;
            a.busyUntil=now+Parcel.ANIMATION;
            enter(a,now+Parcel.HANG,a.portAngle());
        }

        void enter(End from,long start,float angle) {
            edge=path.steps.get(step++);
            End to=edge.a==from ? edge.b : edge.a;
            var delta=to.position().subtract(from.position());
            float exit=from.factory.body.localBearing(delta)-35*Math.signum(from.rpm);
            float sweep=Parcel.turn(angle,exit,from.rpm);
            int turn=Parcel.ticks(sweep,from.rpm);
            double chain=to.hook(to.factory.body.localBearing(delta.scale(-1))+35*Math.signum(to.rpm))
                    .distanceTo(from.hook(exit));
            int duration=Math.clamp((int)Math.ceil(chain*360/Math.abs(edge.speed)),1,1200);
            due=start+turn+duration;
            show(new Parcel(id,start,duration,edge.b==from,
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(box.getItem()),
                    Leg.HOP,angle,sweep,turn,step==1 ? from.port.subtract(from.wheel) : null));
        }

        void show(Parcel parcel) {
            visual=parcel;
            edge.boxes.add(parcel);
            edge.dirty=true;
        }

        void leave() {
            edge.boxes.remove(visual);
            edge.dirty=true;
        }

        void remove() {
            leave();
            if (visual.leg()!=Leg.CATCH) source.booked&=~(1<<slot);
            source.machine.parcels--;
            source.machine.packedGlass-=count;
            path.sink.machine.incomingGlass-=count;
        }

        boolean advance(long now) {
            if (now<due) return false;
            if (visual.leg()==Leg.CATCH) return true;
            var inv=source.frog.inventory;
            if (inv.getStackInSlot(slot)!=box) return true;
            var sink=path.sink;
            if (visual.leg()==Leg.HOP) {
                var from=visual.reverse() ? edge.b : edge.a;
                var to=visual.reverse() ? edge.a : edge.b;
                float angle=to.factory.body.localBearing(from.position().subtract(to.position()))+35*Math.signum(to.rpm);
                leave();
                if (step<path.steps.size()) {
                    enter(to,now,angle);
                } else {
                    float sweep=Parcel.turn(angle,sink.portAngle(),to.rpm);
                    int turn=Parcel.ticks(sweep,to.rpm);
                    due=now+turn;
                    show(new Parcel(id,now,Parcel.ticks(360,to.rpm),visual.reverse(),visual.model(),
                            Leg.WAIT,angle,sweep,turn,sink.port.subtract(sink.wheel)));
                }
                return false;
            }
            int empty=now<sink.busyUntil ? -1 : sink.freeSlot();
            if (empty<0) {
                due+=visual.duration();
                return false;
            }
            // Single server-thread handoff. Never call the native server catch (it inserts a copy).
            inv.setStackInSlot(slot,ItemStack.EMPTY);
            sink.frog.inventory.setStackInSlot(empty,box);
            source.booked&=~(1<<slot); // the slot can be reused while the frog is swallowing
            delivered+=count;
            source.machine.packedGlass-=count;
            sink.machine.incomingGlass-=count;
            sink.machine.bufferedGlass+=count;
            count=0;
            sink.busyUntil=due=now+Parcel.ANIMATION;
            leave();
            show(new Parcel(id,now,Parcel.ANIMATION,visual.reverse(),visual.model(),
                    Leg.CATCH,sink.portAngle(),0,1,visual.port()));
            return false;
        }
    }

    void reset() {
        clear();
        viewers.clear();
        removed.clear();
        delivered=0;
    }

    void clear() {
        if (ends.isEmpty()) return;
        for (var e : ends.values()) e.disconnect();
        ends.clear();
        connect();
    }

    void publish(ServerLevel level, StormIdentity identity, Set<UUID> observers) {
        if (edges.isEmpty() && removed.isEmpty()) {
            viewers.clear();
            return;
        }
        viewers.retainAll(observers);
        for (var id : observers) {
            var player = level.getServer().getPlayerList().getPlayer(id);
            if (player==null || player.serverLevel()!=level) continue;
            boolean initial = viewers.add(id) || level.getGameTime()%200==0;
            for (var old : removed) PacketDistributor.sendToPlayer(player,old.message(identity,0));
            for (var route : edges) if (initial || route.dirty)
                PacketDistributor.sendToPlayer(player,route.message(identity,route.speed));
        }
        removed.clear();
        for (var route : edges) route.dirty = false;
    }

}
