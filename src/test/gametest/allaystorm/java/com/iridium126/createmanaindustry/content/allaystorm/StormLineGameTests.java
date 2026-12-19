package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlockEntity;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormLineGameTests {
    @GameTest(template = "storm_combat_test", timeoutTicks = 2100, batch = "orientation0")
    public static void north(GameTestHelper h) {
        new Trial(h, Rotation.NONE).start();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 2400, batch = "integrated")
    public static void integrated(GameTestHelper h) {
        var trial=new Trial(h,Rotation.NONE);
        trial.integrated=true;
        trial.start();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 2100, batch = "orientation1")
    public static void east(GameTestHelper h) {
        new Trial(h, Rotation.CLOCKWISE_90).start();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 2100, batch = "orientation2")
    public static void south(GameTestHelper h) {
        new Trial(h, Rotation.CLOCKWISE_180).start();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 3200, batch = "orientation3")
    public static void west(GameTestHelper h) {
        new Trial(h, Rotation.COUNTERCLOCKWISE_90).start();
    }

    @GameTest(template = "storm_combat_test", batch = "factory_embedding", timeoutTicks = 200)
    public static void embed(GameTestHelper h) {
        var level = h.getLevel();
        var origin = h.absolutePos(new BlockPos(3,4,3));
        level.setBlockAndUpdate(origin,Blocks.AMETHYST_BLOCK.defaultBlockState());
        var body = StormGeodeSable.assemble(level,origin,List.of(origin));
        body.retain(true);
        body.control = step -> step.impulse(step.gravity.scale(-step.dt));
        h.runAfterDelay(3,()-> {
            try {
                var center = body.plotAnchor().above(5);
                var shell = new ArrayList<BlockPos>();
                for (var rel : BlockPos.betweenClosed(-5,-5,-5,5,5,5)) {
                    if (Math.max(Math.abs(rel.getX()),Math.max(Math.abs(rel.getY()),Math.abs(rel.getZ())))!=5) continue;
                    var pos = center.offset(rel);
                    level.setBlockAndUpdate(pos,Blocks.AMETHYST_BLOCK.defaultBlockState());
                    shell.add(pos);
                }
                var envelope = new StormEnvelope(shell);
                var factory = new StormFactory(level,body,shell);
                factory.natural.addAll(shell);
                var plan = List.<StormMachine>of();
                for (int i=0;i<300 && plan.isEmpty();i++) plan=factory.plan(List.of(StormMachine.Kind.GLASS_LINE));
                h.assertTrue(plan.size()==1,"no glass site");
                var line = plan.getFirst();
                h.assertTrue(line.targets.keySet().stream().allMatch(envelope::inside),"external glass site");
                level.setBlockAndUpdate(line.input,Blocks.DIAMOND_BLOCK.defaultBlockState());
                factory.changed(line.input);
                h.assertTrue(!line.fits(level,body,java.util.Set.of(),factory.natural,factory.locked),"excavated player block");
                level.removeBlock(line.input,false);
                plan = List.of();
                for (int i=0;i<500 && plan.isEmpty();i++)
                    plan=factory.plan(List.of(StormMachine.Kind.MIX,StormMachine.Kind.MIST));
                h.assertTrue(plan.size()==2,"no paired site");
                var mist = plan.getLast();
                long buried = mist.targets.entrySet().stream().filter(e ->
                        com.simibubi.create.AllBlocks.FLUID_TANK.has(e.getValue()) && envelope.inside(e.getKey())).count();
                h.assertTrue(buried>=54 && !envelope.inside(mist.nozzle),"tank hidden cells "+buried);
                h.assertTrue(factory.build(plan,()->{}),"paired build");
                h.assertTrue(new StormFactory(level,body,shell).machines.size()==2,"lost pair after reload");
                h.succeed();
            } catch (RuntimeException failure) {
                CreateManaIndustry.LOGGER.error("Embedding fixture",failure);
                throw failure;
            } finally { if (!body.removed()) body.remove(); }
        });
    }


    private static final class Trial {
        final GameTestHelper h;
        final ServerLevel level;
        final Rotation turn;
        StormGeodeSable.Body body, refining;
        StormFactory factory, refinery;
        final AllayStormData storm = AllayStormData.create(BlockPos.ZERO,16384,1,2);
        final java.util.BitSet reserved = new java.util.BitSet();
        final StormWarehouse stock = new StormWarehouse(storm,reserved);
        final List<StormArrival.Dispatch> pickups = new ArrayList<>(), deliveries = new ArrayList<>();
        final List<StormArrival.Dispatch> crew = new ArrayList<>();
        BlockPos base;
        int ticks, glass, blocks, firstShot;
        boolean integrated;
        final StormChain chain = new StormChain();
        net.minecraft.world.phys.Vec3 center, secondCenter;
        boolean interrupted;

        Trial(GameTestHelper h, Rotation turn) {
            this.h = h;
            level = h.getLevel();
            this.turn = turn;
        }

        BlockPos p(int x, int y, int z) {
            if (z<0) return refining.plotAnchor().offset(new BlockPos(x,y+1,z+4).rotate(turn));
            return base.offset(new BlockPos(x,y,z).rotate(turn));
        }

        void start() {
            var origin = h.absolutePos(new BlockPos(3,3,3));
            level.setBlockAndUpdate(origin, Blocks.AMETHYST_BLOCK.defaultBlockState());
            body = StormGeodeSable.assemble(level,origin,List.of(origin));
            body.retain(true);
            body.control = step -> step.impulse(step.gravity.scale(-step.dt));
            base = body.plotAnchor().offset(new BlockPos(-4,1,-3).rotate(turn));
            // Keep the two physical hulls apart as well as using separate plots.
            var second = origin.above(20);
            level.setBlockAndUpdate(second,Blocks.AMETHYST_BLOCK.defaultBlockState());
            refining = StormGeodeSable.assemble(level,second,List.of(second));
            refining.retain(true);
            refining.control = step -> step.impulse(step.gravity.scale(-step.dt));
            h.runAfterDelay(3,this::build);
        }

        void build() {
            var shell = List.of(p(0,2,2),p(5,3,5),p(7,5,1),body.plotAnchor());
            for (var cell : shell) level.setBlockAndUpdate(cell,Blocks.AMETHYST_BLOCK.defaultBlockState());
            factory = new StormFactory(level,body,shell);
            factory.natural.addAll(shell);
            var glassLine = new StormMachine(StormMachine.Kind.GLASS_LINE,base,turn);
            var plan = List.<StormMachine>of();
            for (int i=0;i<150 && plan.isEmpty();i++) plan = factory.plan(List.of(StormMachine.Kind.GLASS_LINE));
            h.assertTrue(!plan.isEmpty(),"glass site");
            // Exercise a specific orientation through the same preflight and commit.
            h.assertTrue(factory.build(List.of(glassLine),()->{}),"glass construction "+turn);
            h.assertTrue(level.getBlockState(p(7,5,1)).is(Blocks.AMETHYST_BLOCK)
                    && !factory.locked.contains(p(7,5,1)),"template air excavated");
            h.assertTrue(!StormFactory.compatible(factory.machines,StormMachine.Kind.MIST),"shared mist plot");
            storm.active = true;
            factory.recruit(storm,reserved,(id,pos,r)->{},crew::add);
            h.assertTrue(crew.size()==2 && factory.crankRoster().isEmpty(),"pending workers persisted");
            for (var worker : crew) {
                h.assertTrue(worker.entry!=null && !worker.target().equals(worker.localSeat),"no exterior approach");
                h.assertTrue(worker.work.attach(worker.member),"attach");
            }
            var saved=factory.crankRoster();
            var expected=(java.util.BitSet)reserved.clone();
            h.assertTrue(saved.size()==2,"missing confirmed cranks");
            for (var worker : crew) worker.work.finish(StormArrival.Result.INVALID,worker.member,null,null);
            crew.clear();
            factory=new StormFactory(level,body,shell);
            factory.restoreCranks(saved,storm,reserved,(id,pos,r)->{},crew::add,2);
            h.assertTrue(crew.size()==2 && crew.stream().allMatch(w->w.attached)
                    && expected.equals(reserved),"failed to restore original drivers");
            factory.restoreCranks(saved,storm,reserved,(id,pos,r)->{},crew::add,2);
            h.assertTrue(crew.size()==2,"duplicate drivers");
            factory.power();

            var mix = new StormMachine(StormMachine.Kind.MIX,p(1,0,-3),turn);
            var mist = new StormMachine(StormMachine.Kind.MIST,p(1,0,-8),turn);
            refinery = new StormFactory(level,refining,List.of(refining.plotAnchor()));
            refinery.machines.addAll(List.of(mix,mist));
            h.assertTrue(!StormFactory.compatible(refinery.machines,StormMachine.Kind.GLASS_LINE),"glass on mist plot");
            if (integrated) {
                refinery.machines.add(new StormMachine(StormMachine.Kind.CRUSH,mix.p(-5,2,0),turn));
                refinery.machines.add(new StormMachine(StormMachine.Kind.WASH,mix.p(3,-1,3),turn));
                refinery.machines.add(new StormMachine(StormMachine.Kind.SMELT,mix.p(-5,-1,3),turn));
                stock.accelerator=stock.crusher=stock.washer=true;
            }
            for (var machine : refinery.machines) {
                machine.support.forEach(pos -> level.setBlockAndUpdate(pos,Blocks.SMOOTH_BASALT.defaultBlockState()));
                machine.targets.forEach(level::setBlockAndUpdate);
                for (var station : machine.stations) if (station.sign()!=0)
                    StormCrank.drive((HandCrankBlockEntity)level.getBlockEntity(station.port()),station.speed(256));
            }
            h.assertTrue(StormChain.configure(refinery,mix),"mix port");
            var burner = p(1,0,-4);
            level.setBlockAndUpdate(burner,level.getBlockState(burner).setValue(
                    com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock.HEAT_LEVEL,
                    com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock.HeatLevel.IDLE));
            ((AllayBurnerBlockEntity)level.getBlockEntity(burner)).bindStorm(7);
            h.assertTrue(StormFactory.primeTank(level,mist),"tank");
            h.runAfterDelay(10,this::feed);
        }

        IItemHandler items(BlockPos pos) {
            return level.getCapability(Capabilities.ItemHandler.BLOCK,pos,Direction.UP);
        }

        void checkHandoff() {
            var probe=new StormChain();
            var a=factory.machines.getFirst();
            var b=refinery.machines.getFirst();
            var barrel=items(a.output);
            var basin=((BasinBlockEntity)level.getBlockEntity(b.input)).getInputInventory();
            var gear=(KineticBlockEntity)level.getBlockEntity(b.p(-1,4,-1));
            var speed=gear.getSpeed();
            var frog=(com.simibubi.create.content.logistics.packagePort.frogport.FrogportBlockEntity)level.getBlockEntity(a.p(1,1,5));
            for (int rpm : new int[]{0,256,-256}) {
                gear.setSpeed(rpm);
                probe.begin();
                probe.offer(factory,a);
                probe.offer(refinery,b);
                if (rpm<0) frog.inventory.setStackInSlot(0,com.simibubi.create.content.logistics.box.PackageItem.containing(
                        List.of(new ItemStack(Items.GLASS,37),new ItemStack(Items.GLASS,46))));
                probe.tick(0);
                h.assertTrue((a.parcels==1)==(rpm<0),"invalid dispatch at rpm "+rpm);
            }
            gear.setSpeed(speed);
            h.assertTrue(basin.insertItem(0,new ItemStack(Items.GLASS,64),false).isEmpty(),"probe full basin");
            var receiver=(com.simibubi.create.content.logistics.packagePort.frogport.FrogportBlockEntity)
                    level.getBlockEntity(b.p(-1,2,-1));
            var original=frog.inventory.getStackInSlot(0).copy();
            for (int slot=0;slot<receiver.inventory.getSlots();slot++)
                receiver.inventory.setStackInSlot(slot,com.simibubi.create.content.logistics.box.PackageStyles.getDefaultBox());
            for (int i=1;i<=1300;i++) probe.tick(i);
            h.assertTrue(probe.delivered==0 && ItemStack.matches(frog.inventory.getStackInSlot(0),original)
                    && b.incomingGlass==83 && factory.logistics.busy(a,true,0),"full port lost reservation");
            receiver.inventory.setStackInSlot(0,ItemStack.EMPTY);
            for (int i=1301;i<=1350;i++) probe.tick(i);
            h.assertTrue(probe.delivered==83 && b.incomingGlass==0 && b.bufferedGlass==83
                    && frog.inventory.getStackInSlot(0).isEmpty()
                    && ItemStack.matches(receiver.inventory.getStackInSlot(0),original),"whole box handoff");
            for (int slot=1;slot<receiver.inventory.getSlots();slot++) receiver.inventory.setStackInSlot(slot,ItemStack.EMPTY);
            h.assertTrue(basin.extractItem(0,64,false).getCount()==64,"probe drain");
            probe.tick(1355);
            h.assertTrue(b.bufferedGlass==19 && basin.extractItem(0,64,false).getCount()==64,"local partial unpack");
            probe.tick(1360);
            h.assertTrue(probe.delivered==83 && receiver.inventory.getStackInSlot(0).isEmpty()
                    && basin.extractItem(0,64,false).getCount()==19,"duplicate package");
            var other=com.simibubi.create.content.logistics.box.PackageItem.containing(List.of(new ItemStack(Items.APPLE,5)));
            com.simibubi.create.content.logistics.box.PackageItem.addAddress(other,"test");
            frog.inventory.setStackInSlot(0,other);
            for (int i=1361;i<=2700;i++) probe.tick(i);
            h.assertTrue(ItemStack.matches(receiver.inventory.getStackInSlot(0),other)
                    && frog.inventory.getStackInSlot(0).isEmpty(),"non-recipe cargo");
            receiver.inventory.setStackInSlot(0,ItemStack.EMPTY);
            probe.reset();
        }

        void checkRecovery() {
            var data=AllayStormData.create(BlockPos.ZERO,256,1,2);
            data.active=true;
            var busy=new java.util.BitSet();
            var warehouse=new StormWarehouse(data,busy);
            var line=factory.machines.getFirst();
            for (int i=0;i<28;i++)
                warehouse.refund(new StormWarehouse.Job(i,null,new ItemStack(Items.COBBLESTONE),64,false));
            var tasks=new ArrayList<StormArrival.Dispatch>();
            var scheduler=new StormLogistics(factory);
            for (int i=0;i<12;i++) {
                scheduler.wake();
                scheduler.tick(data,warehouse,busy,(id,pos,r)->{},tasks::add);
            }
            h.assertTrue(tasks.size()==27 && line.inbound==1728,"barrel reservation "+tasks.size());
            arrive(body,tasks);
            h.assertTrue(warehouse.total(Items.COBBLESTONE)==64,"barrel delivery");
            for (int i=0;i<27;i++) h.assertTrue(items(line.input).getStackInSlot(i).getCount()==64,"slot "+i);
            var frog=(com.simibubi.create.content.logistics.packagePort.frogport.FrogportBlockEntity)level.getBlockEntity(line.p(1,1,5));
            var packer=(com.simibubi.create.content.logistics.packager.PackagerBlockEntity)level.getBlockEntity(line.p(1,0,5));
            frog.inventory.setStackInSlot(1,com.simibubi.create.content.logistics.box.PackageItem.containing(
                    List.of(new ItemStack(Items.GLASS,13),new ItemStack(Items.AMETHYST_BLOCK,7))));
            packer.inventory.setStackInSlot(0,com.simibubi.create.content.logistics.box.PackageItem.containing(
                    List.of(new ItemStack(Items.SAND,9),new ItemStack(Items.IRON_NUGGET,3))));
            int[] members=java.util.stream.IntStream.range(90,130).toArray();
            busy.set(90,130);
            for (int pass=0;pass<2;pass++) {
                new StormRecovery(warehouse,members).collect(body.blockEntities());
                h.assertTrue(warehouse.total(Items.COBBLESTONE)==1792 && warehouse.total(Items.GLASS)==13
                        && warehouse.total(Items.AMETHYST_BLOCK)==7 && warehouse.total(Items.SAND)==9
                        && warehouse.total(Items.IRON_NUGGET)==3 && warehouse.holds(90),"cargo sweep "+pass);
            }
            h.assertTrue(packer.heldBox.isEmpty() && frog.inventory.getStackInSlot(1).isEmpty(),"package retained");
            long media=StormRecovery.mediaBlocks(refinery);
            long shard=CreateManaIndustry.HEX_ACTIVE ?
                    com.iridium126.createmanaindustry.compat.hexcasting.HexCompat.getShardMediaAmount() : 50000L;
            var mist=refinery.machines.get(1);
            var controller=(com.simibubi.create.content.fluids.tank.FluidTankBlockEntity)level.getBlockEntity(mist.input);
            var tank=controller.getControllerBE().getTankInventory();
            var nozzle=(com.iridium126.createmanaindustry.content.kinetics.kineticatomizer.KineticAtomizerBlockEntity)
                    level.getBlockEntity(mist.nozzle);
            int remaining=tank.getFluidAmount()+nozzle.getFluidHandler(turn.rotate(Direction.WEST)).getFluidInTank(0).getAmount();
            h.assertTrue(media==com.iridium126.createmanaindustry.content.fluids.CMIFluidConversions
                    .fluidAmountToMedia(remaining)/shard/4,"tank count "+media+" for "+remaining+" mB");
            line.stats.cobble=0;
        }

        void feed() {
            if (turn==Rotation.CLOCKWISE_90) checkRecovery();
            if (turn==Rotation.CLOCKWISE_90) checkHandoff();
            center=body.position();
            secondCenter=refining.position();
            if (integrated) {
                var drill=new StormDrillLoot(level,stock,1,16,()->true);
                for (int i=0;i<16;i++) drill.offer(base,new ItemStack(Items.COBBLESTONE,64));
                drill.complete(true);
                drill.release(java.util.stream.IntStream.range(0,16).toArray(),new java.util.BitSet(),
                        body.position(),(id,pos,r)->{});
            } else refill();
            tick();
        }

        void refill() {
            for (int i=0;i<8;i++)
                h.assertTrue(ItemHandlerHelper.insertItemStacked(items(p(3,3,6)),new ItemStack(Items.COBBLESTONE,64),false).isEmpty(),"input");
            var basin = (BasinBlockEntity)level.getBlockEntity(p(1,1,-4));
            h.assertTrue(ItemHandlerHelper.insertItemStacked(basin.getInputInventory(),
                    new ItemStack(Items.IRON_NUGGET,16),false).isEmpty(),"iron refused");
        }

        float speed(int x,int y,int z) {
            return ((KineticBlockEntity)level.getBlockEntity(p(x,y,z))).getSpeed();
        }

        void verify() {
            int sign = turn.rotate(Direction.EAST).getAxisDirection().getStep();
            h.assertTrue(speed(0,2,2)==2*sign && speed(2,2,5)==-256*sign,"crank RPM "+turn);
            for (int x=5;x<=8;x++) {
                h.assertTrue(speed(x,2,3)==256*sign && speed(x,2,5)==-256*sign
                        && speed(x,4,5)==256*sign,"wheel direction "+turn+" x="+x);
            }
            h.assertTrue(speed(1,5,1)==-256 && speed(1,5,4)==-256,"fan direction "+turn);
            h.assertTrue(speed(4,5,5)==-256 && speed(0,4,-4)==speed(4,5,5),"chain direction "+turn);
            h.assertTrue(speed(4,1,4)==256*turn.rotate(Direction.SOUTH).getAxisDirection().getStep(),"return belt "+turn);
            var ejector = level.getBlockEntity(p(1,2,4)).saveWithoutMetadata(level.registryAccess());
            h.assertTrue(ejector.getInt("ScrollValue")==1024 && "CHARGED".equals(ejector.getString("State")),
                    "ejector "+turn+" "+ejector);
        }

        void arrive(StormGeodeSable.Body site,List<StormArrival.Dispatch> tasks) {
            var origin = net.minecraft.world.phys.Vec3.atLowerCornerOf(site.plotAnchor());
            for (var task : tasks) task.work.finish(StormArrival.Result.ARRIVED,task.member,
                    site.transform(origin.add(task.localSeat)),site.transform(origin.add(task.localPort)));
            tasks.clear();
        }

        void move(StormGeodeSable.Body site,net.minecraft.world.phys.Vec3 origin,double sign) {
            var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level);
            var sub = (dev.ryanhcode.sable.sublevel.ServerSubLevel)container.getSubLevel(site.id());
            var point = new org.joml.Vector3d(origin.x+(turn.ordinal()>=2 ? sign*2*Math.sin(ticks*.035) : 0),origin.y,origin.z);
            var rotation = new org.joml.Quaterniond().rotationY(turn==Rotation.COUNTERCLOCKWISE_90 ? sign*ticks*.025 : 0);
            container.physicsSystem().getPipeline().teleport(sub,point,rotation);
        }

        void tick() {
            move(body,center,1);
            move(refining,secondCenter,-1);
            if (turn!=Rotation.NONE || integrated) {
                var source=factory.machines.getFirst();
                var sink=refinery.machines.getFirst();
                if (ticks%20==0) source.sample(level);
                stock.pendingGlass=stock.glassInProcess=0;
                stock.accountGlass(source);
                stock.basinIron=sink.nuggets;
                stock.basinGlass=sink.glass;
                chain.begin();
                chain.offer(factory,source);
                if (!interrupted && source.parcels>0) {
                    interrupted=true;
                    int n=source.packedGlass;
                    chain.tick(ticks);
                    h.assertTrue(!source.linked && sink.incomingGlass==0 &&
                            items(source.output).getStackInSlot(0).getCount()>=Math.min(n,64),"lost batch on disconnect");
                } else {
                    chain.offer(refinery,sink);
                    int before=chain.delivered;
                    chain.tick(ticks);
                    glass+=chain.delivered-before;
                }
            }
            if (ticks%4==0) {
                arrive(body,pickups);
                int before = stock.total(Items.GLASS);
                arrive(refining,deliveries);
                if (!integrated) glass += before-stock.total(Items.GLASS);
            }
            factory.logistics.tick(storm,stock,reserved,(id,pos,r)->{},pickups::add);
            refinery.logistics.tick(storm,stock,reserved,(id,pos,r)->{},deliveries::add);
            if (integrated) glass=refinery.machines.getFirst().glass+stock.total(Items.AMETHYST_BLOCK)*4;
            stock.production.ticks++;
            blocks = stock.total(Items.AMETHYST_BLOCK);
            if (firstShot==0 && blocks>=257) firstShot=ticks;
            boolean sustained=turn==Rotation.COUNTERCLOCKWISE_90;
            if (++ticks==900 || ticks==1800 || ticks==2700) {
                var net = ((HandCrankBlockEntity)level.getBlockEntity(p(2,2,5))).getOrCreateNetwork();
                CreateManaIndustry.LOGGER.info("Line trial {} {} glass={} blocks={} chain={}/{} stress={}/{}",
                        turn,ticks,glass,blocks,speed(4,5,5),speed(0,4,-4),net.calculateStress(),net.calculateCapacity());
                CreateManaIndustry.LOGGER.info("Chain {} tick={} delivered={} firstShot={} hand={} source={} basin={} reserved={}",
                        turn,ticks,chain.delivered,firstShot,stock.total(Items.GLASS),
                        items(p(1,0,4)).getStackInSlot(0),refinery.machines.getFirst().glass,
                        refinery.machines.getFirst().incomingGlass);
                verify();
                h.assertTrue(net.calculateStress()>0 && net.calculateStress()<=net.calculateCapacity(),"overload");
                if (integrated) {
                    CreateManaIndustry.LOGGER.info("Integrated {} {} glassLine={} crusher={} washedIron={} gravel={}",
                            ticks,stock.production,factory.machines.getFirst().stats.cobble,
                            refinery.machines.get(2).stats.cobble,stock.total(Items.IRON_NUGGET)+stock.basinIron,
                            stock.total(Items.GRAVEL));
                    if (ticks==1800) h.assertTrue(blocks>=8 && stock.production.cobble<=1024 &&
                            factory.machines.getFirst().stats.cobble>0 && refinery.machines.get(2).stats.cobble>0,
                            "no closed loop");
                } else h.assertTrue(blocks>=80 && blocks*4<=glass && glass+stock.total(Items.GLASS)<=512*(sustained ? ticks/900 : 1),"yield "+glass+" glass, "+blocks+" blocks");
            }
            if (sustained && (ticks==900 || ticks==1800)) refill();
            if (ticks==(sustained ? 2700 : 1800)) {
                if (sustained) h.assertTrue(firstShot>0,"failed to supply first shot");
                if (turn!=Rotation.NONE) h.assertTrue(chain.delivered>=32 && interrupted,"chain idle "+turn);
                chain.clear();
                factory.validate();
                h.assertTrue(factory.machines.size()==1 && factory.machines.getFirst().intact(level),"lost glass line");
                for (var worker : crew) worker.work.finish(StormArrival.Result.INVALID,worker.member,null,null);
                var main = (HandCrankBlockEntity)level.getBlockEntity(p(2,2,5));
                h.assertTrue(main.getGeneratedSpeed()==0 && main.calculateAddedStressCapacity()<128,"drive leaked");
                refining.remove();
                body.remove();
                h.succeed();
            } else h.runAfterDelay(1,this::tick);
        }
    }
}
