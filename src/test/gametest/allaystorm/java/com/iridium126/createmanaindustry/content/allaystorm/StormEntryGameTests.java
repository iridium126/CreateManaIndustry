package com.iridium126.createmanaindustry.content.allaystorm;

import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormEntryGameTests {
    @GameTest(template = "storm_combat_test", batch = "factory_fissure", timeoutTicks = 100)
    public static void faceFissure(GameTestHelper h) {
        var level=h.getLevel();
        var origin=h.absolutePos(new BlockPos(3,4,3));
        level.setBlockAndUpdate(origin,Blocks.AMETHYST_BLOCK.defaultBlockState());
        var body=StormGeodeSable.assemble(level,origin,List.of(origin));
        body.retain(true);
        body.control=step->step.impulse(step.gravity.scale(-step.dt));
        h.runAfterDelay(3,()->{
            try {
                var center=body.plotAnchor().above(5);
                var shell=new ArrayList<BlockPos>();
                for (var p:BlockPos.betweenClosed(-5,-5,-5,5,5,5)) {
                    int yz=Math.max(Math.abs(p.getY()),Math.abs(p.getZ()));
                    if (Math.max(Math.abs(p.getX()),yz)!=5 || p.getX()==5 && yz<=3) continue;
                    var pos=center.offset(p);
                    level.setBlockAndUpdate(pos,Blocks.AMETHYST_BLOCK.defaultBlockState());
                    shell.add(pos);
                }
                var factory=new StormFactory(level,body,shell);
                factory.natural.addAll(shell);
                var plan=List.<StormMachine>of();
                for (int i=0;i<300 && plan.isEmpty();i++) plan=factory.plan(List.of(StormMachine.Kind.GLASS_LINE));
                h.assertTrue(!plan.isEmpty() && plan.getFirst().rotation==Rotation.CLOCKWISE_180,"missed east fissure");
                var line=plan.getFirst();
                h.assertTrue(factory.build(plan,()->{}),"fissure build");
                for(var station:line.stations) {
                    var entry=factory.glassEntry(line,station);
                    h.assertTrue(entry.getX()>center.getX()+5 && entry.getY()==station.seat().getY()
                            && entry.getZ()==station.seat().getZ(),"approach missed fissure");
                }
                h.succeed();
            } catch (RuntimeException e) {
                com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.error("Fissure test",e);
                throw e;
            } finally { if(!body.removed()) body.remove(); }
        });
    }

    @GameTest(template = "storm_combat_test", batch = "factory_entry", timeoutTicks = 140)
    public static void crankFlight(GameTestHelper h) {
        var level=h.getLevel();
        var origin=h.absolutePos(new BlockPos(3,40,3));
        level.setBlockAndUpdate(origin,Blocks.AMETHYST_BLOCK.defaultBlockState());
        var body=StormGeodeSable.assemble(level,origin,List.of(origin));
        body.retain(true);
        body.control=step->step.impulse(step.gravity.scale(-step.dt));
        h.runAfterDelay(3,()->{
            var anchor=body.plotAnchor();
            var line=new StormMachine(StormMachine.Kind.GLASS_LINE,anchor.offset(-4,1,-3),Rotation.NONE);
            var shell=List.of(anchor,line.p(0,2,2),line.p(5,3,5),line.p(7,5,1));
            for(var cell:shell) level.setBlockAndUpdate(cell,Blocks.AMETHYST_BLOCK.defaultBlockState());
            var factory=new StormFactory(level,body,shell);
            factory.natural.addAll(shell);
            factory.plan(List.of(line.kind));
            h.assertTrue(factory.build(List.of(line),()->{}),"flight line");
            var storm=AllayStormData.create(origin,16384,level.getGameTime(),11);
            var center=body.position().add(-2,0,0);
            var tag=body.data();
            tag.putLong("Origin",origin.asLong());
            tag.putLongArray("Shape",shell.stream().mapToLong(p->origin.offset(p.subtract(anchor)).asLong()).toArray());
            tag.putByteArray("Groups",new byte[shell.size()]);
            var flight=new StormGeodeFlight(StormGeodePackets.CARRY,level.getGameTime(),center,center.add(0,-20,0),2,8,
                    new StormGeodeMotion.Orbit(2,0,0,0,1),List.of(StormGeodeAttack.seatAt(BlockPos.ZERO.below().asLong())),new int[]{0});
            tag.put(StormGeodeFlight.KEY,flight.save(StormIdentity.of(level,storm).epoch()));
            body.persist(tag);
            body.control=null;
            var attack=new StormGeodeAttack(level);
            var reserved=new java.util.BitSet();
            var ids=new java.util.concurrent.atomic.AtomicInteger(1);
            var observer=java.util.UUID.randomUUID();
            var rings=new StormRings();
            attack.inventory=new StormWarehouse(storm,reserved);
            attack.resumeFlights(storm,center,reserved,ids::incrementAndGet,f->{});
            h.assertTrue(reserved.get(0),"missing carrier");
            h.runAfterDelay(1,new Runnable(){
                int dead=-1;
                boolean entered;
                public void run(){
                    var frames=new ArrayList<StormGeodePackets.Frame>();
                    attack.tick(storm,center,List.of(),dead<0 ? java.util.Set.of(observer) : java.util.Set.of(),
                            reserved,(m,p,r)->{},rings,ids::incrementAndGet,frames::add);
                    var saved=body.data().getCompound(StormGeodeFlight.KEY).getList("Cranks",10);
                    for(var f:frames) if(body.id().equals(f.body())){
                        var ready=new java.util.BitSet();
                        for(var seat:f.seats()){
                            if(seat.state()==StormGeodePackets.CHASE && seat.lane()>0) ready.set(seat.lane());
                            if(seat.entry()!=null && seat.entry().duration(seat.local())>0){
                                entered=true;
                                h.assertTrue(saved.size()<2,"powered at exterior point");
                            }
                        }
                        if(!ready.isEmpty()) attack.ready(observer,List.of(new StormGeodePackets.Arrival(f.id(),f.revision(),ready.toLongArray())));
                    }
                    var main=(HandCrankBlockEntity)level.getBlockEntity(line.p(2,2,5));
                    if(saved.size()==2){
                        h.assertTrue(main.getGeneratedSpeed()==-256,"main crank did not engage");
                        h.assertTrue(entered && reserved.cardinality()==3,"missing rigid entry or duplicate drivers");
                        if(dead<0){
                            dead=saved.getCompound(0).getInt("Member");
                            storm.dead.set(dead);
                        }else{
                            h.assertTrue(!reserved.get(dead),"dead driver retained");
                            var original=(java.util.BitSet)reserved.clone();
                            attack.unload();
                            reserved.clear();
                            var next=new StormGeodeAttack(level);
                            frames.clear();
                            next.resumeFlights(storm,center,reserved,ids::incrementAndGet,frames::add);
                            h.assertTrue(original.equals(reserved) && frames.stream().anyMatch(f->f.initial()
                                    && f.seats().stream().filter(s->s.entry()!=null).count()==2),"lost crank snapshot");
                            next.unload();
                            body.remove();
                            h.succeed();
                            return;
                        }
                    } else h.assertTrue(main.getGeneratedSpeed()==0,"early power");
                    h.runAfterDelay(1,this::run);
                }
            });
        });
    }

}
