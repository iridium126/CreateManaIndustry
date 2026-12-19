package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Leg;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Link;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Parcel;
import com.simibubi.create.content.logistics.packagePort.PackagePortBlockEntity;
import com.simibubi.create.content.logistics.packagePort.PackagePortTarget.ChainConveyorFrogportTarget;
import com.simibubi.create.content.logistics.packagePort.frogport.FrogportBlockEntity;
import java.util.Collection;
import java.util.IdentityHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.LevelAccessor;

/** Short-lived client targets let both Create renderers animate the actual port.
 * Never register a route or allow a second transfer on the local conveyor. */
final class StormChainPorts {
    private static final IdentityHashMap<FrogportBlockEntity,Target> active=new IdentityHashMap<>();

    private static final class Target extends ChainConveyorFrogportTarget {
        final int id;
        final Leg leg;
        boolean seen;

        Target(Parcel box) {
            super(box.port().multiply(-1),box.angle()+ (box.leg()==Leg.WAIT ? box.sweep() : 0),(BlockPos)null,false);
            id=box.id();
            leg=box.leg();
        }

        @Override public void register(PackagePortBlockEntity port,LevelAccessor level,BlockPos pos) {}
        @Override public void deregister(PackagePortBlockEntity port,LevelAccessor level,BlockPos pos) {}
    }

    static boolean active() { return !active.isEmpty(); }

    private static void release(FrogportBlockEntity frog,Target target) {
        if (frog.target!=target && frog.target!=null) return;
        frog.target=null;
        frog.animatedPackage=null;
        frog.animationProgress.startWithValue(0);
        frog.anticipationProgress.startWithValue(0);
        frog.currentlyDepositing=false;
    }

    static void clear() {
        active.forEach(StormChainPorts::release);
        active.clear();
    }

    static void tick(Minecraft mc,Collection<Link> links,long now) {
        if (mc.isPaused() || !mc.level.tickRateManager().runsNormally()) return;
        for (var target : active.values()) target.seen=false;
        for (var link : links) {
            if (!link.identity().equals(AllayStormRuntime.INSTANCE.identity())) continue;
            for (var box : link.parcels()) {
                if (box.port()==null) continue;
                boolean deposit=box.leg()==Leg.HOP;
                long age=now-box.start()+(deposit ? Parcel.HANG : 0);
                if (box.leg()==Leg.WAIT) {
                    long remaining=box.arrival()-now;
                    if (remaining<0) remaining=Math.floorMod(remaining,box.duration());
                    if (remaining>4) continue;
                } else if (age<0 || age>=Parcel.ANIMATION) continue;
                animate(mc,link,box,deposit,age);
            }
        }
        var it=active.entrySet().iterator();
        while (it.hasNext()) {
            var e=it.next();
            if (e.getValue().seen) continue;
            release(e.getKey(),e.getValue());
            it.remove();
        }
    }

    private static void animate(Minecraft mc,Link link,Parcel box,boolean deposit,long age) {
        boolean first=deposit!=box.reverse();
        var container=dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(mc.level);
        if (container==null || !(container.getSubLevel(first ? link.source() : link.destination())
                instanceof dev.ryanhcode.sable.sublevel.ClientSubLevel sub)) return;
        var wheel=sub.getPlot().getCenterBlock().offset(first ? link.from() : link.to());
        if (!(mc.level.getBlockEntity(wheel.offset(box.port())) instanceof FrogportBlockEntity frog)
                || frog.acceptsPackages || frog.isVirtual()) return;
        if (box.leg()==Leg.WAIT && frog.isBackedUp()) return;
        var old=active.get(frog);
        if (frog.target!=null && frog.target!=old) return;
        if (old!=null && old.id==box.id() && old.leg==box.leg()) {
            old.seen=true;
            frog.target=old;
            if (deposit && age>=Parcel.HANG) frog.animatedPackage=null;
            return;
        }
        if (box.leg()==Leg.WAIT && old!=null && old.seen) return;
        if (old!=null && old.leg!=Leg.WAIT) release(frog,old);
        var target=new Target(box);
        active.put(frog,target);
        target.seen=true;
        frog.target=target;
        if (box.leg()==Leg.WAIT) {
            frog.anticipate();
        } else {
            frog.startAnimation(BuiltInRegistries.ITEM.get(box.model()).getDefaultInstance(),deposit);
            for (int i=0;i<age;i++) frog.animationProgress.tickChaser();
            if (deposit && age>=Parcel.HANG) frog.animatedPackage=null;
        }
    }
}
