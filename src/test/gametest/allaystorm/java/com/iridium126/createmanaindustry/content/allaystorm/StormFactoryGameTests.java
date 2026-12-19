package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.fluids.mist.MistFieldStore;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlockEntity;
import com.iridium126.createmanaindustry.content.kinetics.kineticatomizer.KineticAtomizerBlockEntity;
import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlock;
import com.simibubi.create.content.kinetics.fan.EncasedFanBlockEntity;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.infrastructure.config.AllConfigs;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import java.util.ArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import org.joml.Quaterniond;
import org.joml.Vector3d;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormFactoryGameTests {
    @GameTest(template = "storm_combat_test", batch = "factory_capture")
    public static void reversibleBurner(GameTestHelper h) {
        var level = h.getLevel();
        var key = com.iridium126.createmanaindustry.CMIAttachments.STORM_DATA.get();
        var old = level.getData(key);
        var pos = h.absolutePos(new BlockPos(2,3,2));
        var storm = AllayStormData.create(pos,16384,1,5);
        storm.active = true;
        level.setData(key,storm);
        try {
            var captures = com.iridium126.createmanaindustry.content.burner.BurnerCaptures.get(level);
            for (int id=1;id<=2;id++) {
                level.setBlockAndUpdate(pos,com.iridium126.createmanaindustry.CMIBlocks.ALLAY_BURNER.getDefaultState()
                        .setValue(AllayBurnerBlock.HEAT_LEVEL,AllayBurnerBlock.HeatLevel.IDLE));
                var be = (AllayBurnerBlockEntity)level.getBlockEntity(pos);
                h.assertTrue(AllayStormManager.enterBurner(level,id,Vec3.atCenterOf(pos),be)
                        && storm.paused.get(id) && storm.dead.get(id),"not paused");
                var token = be.capturedAllay();
                if (id==1) {
                    be.releaseStorm();
                    h.assertTrue(!storm.dead.get(id) && !storm.paused.get(id) && captures.find(token)==null,"restore");
                } else {
                    var drops = net.minecraft.world.level.block.Block.getDrops(level.getBlockState(pos),level,pos,be);
                    h.assertTrue(drops.stream().anyMatch(s -> token.equals(
                            com.iridium126.createmanaindustry.content.burner.BurnerCaptures.token(s))),"missing capture drop");
                    level.removeBlock(pos,false);
                    be.returnCapture(Vec3.atCenterOf(pos));
                    h.assertTrue(storm.dead.get(id) && !storm.paused.get(id) && captures.find(token)!=null,"duplicate restore");
                    captures.consume(token);
                }
            }
            h.succeed();
        } finally { level.setData(key,old); }
    }

    @GameTest(template = "storm_combat_test", batch = "factory_protect")
    public static void impactProtection(GameTestHelper h) {
        var level = h.getLevel();
        var p = h.absolutePos(new BlockPos(2,3,2));
        var barrel = p.above();
        level.setBlockAndUpdate(p,Blocks.AMETHYST_BLOCK.defaultBlockState());
        level.setBlockAndUpdate(barrel,Blocks.BARREL.defaultBlockState());
        var inv = (net.minecraft.world.Container)level.getBlockEntity(barrel);
        inv.setItem(0,new ItemStack(Items.DIAMOND,4));
        var point = Vec3.atCenterOf(p.above(24));
        var plan = new StormBlast.BodyPlan(java.util.List.of(p,barrel),42,()->{},()->{},false,
                pos -> pos.equals(p) || pos.equals(barrel));
        java.util.function.Consumer<net.neoforged.neoforge.event.level.ExplosionEvent.Start> veto =
                e -> { if (e.getExplosion().center().equals(point)) e.setCanceled(true); };
        var bus = net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
        bus.addListener(veto);
        try {
            StormBlast.impactNow(level,point,1,x->false,plan,r->h.assertTrue(!r.accepted(),"cancel ignored"));
        } finally { bus.unregister(veto); }
        h.assertTrue(!level.isEmptyBlock(p),"veto lost body");
        java.util.function.Consumer<net.neoforged.neoforge.event.level.ExplosionEvent.Detonate> protect =
                e -> e.getAffectedBlocks().remove(barrel);
        bus.addListener(protect);
        try {
            StormBlast.impactNow(level,point,1,x->false,plan,r->h.assertTrue(r.accepted(),"not accepted"));
        } finally { bus.unregister(protect); }
        h.assertTrue(level.isEmptyBlock(p) && level.getBlockEntity(barrel)==inv && inv.getItem(0).getCount()==4,
                "protected inventory lost");
        h.succeed();
    }

    private enum Mode { WORLD, FIXED, MOVING, ROTATING }

    @GameTest(template = "storm_combat_test", timeoutTicks = 500, batch = "factory")
    public static void factoryWorld(GameTestHelper h) { run(h, Mode.WORLD); }
    @GameTest(template = "storm_combat_test", timeoutTicks = 500, batch = "factory")
    public static void factoryFixed(GameTestHelper h) { run(h, Mode.FIXED); }
    @GameTest(template = "storm_combat_test", timeoutTicks = 500, batch = "factory")
    public static void factoryMoving(GameTestHelper h) { run(h, Mode.MOVING); }
    @GameTest(template = "storm_combat_test", timeoutTicks = 500, batch = "factory")
    public static void factoryRotating(GameTestHelper h) { run(h, Mode.ROTATING); }

    @GameTest(template = "storm_combat_test", timeoutTicks = 180, batch = "factory_search")
    public static void factorySearchAndWorkerLifecycle(GameTestHelper h) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        var level = h.getLevel();
        var origin = h.absolutePos(new BlockPos(3,3,3));
        var plane = new ArrayList<BlockPos>();
        for (int x=-2;x<=2;x++) for (int y=-2;y<=2;y++) {
            var p = origin.offset(x,y,0);
            plane.add(p);
            level.setBlockAndUpdate(p,Blocks.AMETHYST_BLOCK.defaultBlockState());
        }
        var body = StormGeodeSable.assemble(level,origin,plane);
        body.retain(true);
        body.control = step -> step.impulse(step.gravity.scale(-step.dt));
        h.runAfterDelay(3, () -> {
            try {
                h.assertTrue(!body.removed(),"missing plot before search");
                var shell = plane.stream().map(p -> body.plotAnchor().offset(p.subtract(origin))).toList();
                var factory = new StormFactory(level,body,shell);
                java.util.List<StormMachine> plan = java.util.List.of();
                for (int i=0;i<64 && plan.isEmpty();i++) plan = factory.plan(java.util.List.of(StormMachine.Kind.CRUSH));
                h.assertTrue(plan.size() == 1, "no external crusher site");
                var m = plan.getFirst();
                boolean[] released = {false};
                h.assertTrue(factory.build(plan,() -> released[0] = level.getBlockState(m.input).isAir())
                        && released[0] && m.intact(level), "failed immediate construction");
                var reload = new StormFactory(level,body,shell);
                h.assertTrue(reload.machines.size() == 1,"lost installation on reload");
                var reserved = new java.util.BitSet();
                var workers = new ArrayList<StormArrival.Dispatch>();
                var storm = AllayStormData.create(BlockPos.ZERO,16384,1,2);
                reload.recruit(storm,reserved,(id,pos,r) -> {},workers::add);
                h.assertTrue(workers.size()==2 && reserved.cardinality()==2,"wrong crew");
                for (var task : workers) h.assertTrue(task.work.attach(task.member),"failed crank arrival");
                reload.power();
                var crank = (HandCrankBlockEntity)level.getBlockEntity(m.stations.getFirst().port());
                h.assertTrue(Math.abs(crank.getGeneratedSpeed())==AllConfigs.server().kinetics.maxRotationSpeed.get(),
                        "crank lacks max RPM");
                for (var task : workers) task.work.finish(StormArrival.Result.INVALID,task.member,null,null);
                h.assertTrue(reserved.isEmpty() && crank.getGeneratedSpeed()==0,"leaked operator");
                level.setBlockAndUpdate(m.input,Blocks.DIAMOND_BLOCK.defaultBlockState());
                reload.changed(m.input);
                reload.validate();
                h.assertTrue(reload.machines.isEmpty() && level.getBlockState(m.input).is(Blocks.DIAMOND_BLOCK),
                        "player block lost");
                h.succeed();
            } finally { if (!body.removed()) body.remove(); }
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100, batch = "factory_mist")
    public static void factoryCrossSpaceMist(GameTestHelper h) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        var level = h.getLevel();
        var origin = h.absolutePos(new BlockPos(2,3,3));
        var second = origin.east(3);
        level.setBlockAndUpdate(origin,Blocks.AMETHYST_BLOCK.defaultBlockState());
        level.setBlockAndUpdate(second,Blocks.AMETHYST_BLOCK.defaultBlockState());
        var a = StormGeodeSable.assemble(level,origin,java.util.List.of(origin));
        var b = StormGeodeSable.assemble(level,second,java.util.List.of(second));
        for (var body : java.util.List.of(a,b)) {
            body.retain(true);
            body.control = step -> step.impulse(step.gravity.scale(-step.dt));
        }
        h.runAfterDelay(3, () -> {
            var src = a.plotAnchor();
            var basin = b.plotAnchor();
            var id = net.minecraft.core.registries.BuiltInRegistries.FLUID.getKey(net.minecraft.world.level.material.Fluids.WATER);
            var water = new FluidStack(net.minecraft.world.level.material.Fluids.WATER,1000);
            try {
                h.assertTrue(!a.removed() && !b.removed(),"missing plot before mist");
                // Exceed the small-field shortcut, forcing the spatial index.
                for (int n = 1; n <= 5; n++) MistFieldStore.addTimed(level,origin.east(64*n),water,4,level.getGameTime()+20);
                MistFieldStore.setActive(level,src,true,8,water);
                MistFieldStore.addCapacity(level,src,100);
                h.assertTrue(MistFieldStore.hasMatchingMist(level,basin,id,.1)
                        && id.equals(MistFieldStore.getFluidType(level,origin)),"cross-space concentration");
                h.assertTrue(MistFieldStore.reserve(level,basin,id,40)
                        && MistFieldStore.availableCapacity(level,origin,id,true)==60,"reservation across plots");
                h.assertTrue(MistFieldStore.consumeCapacity(level,origin,id,80,true)==60
                        && MistFieldStore.availableCapacity(level,basin,id,false)==40,"capacity duplicated");
                MistFieldStore.setActive(level,src,false,0);
                h.assertTrue(!MistFieldStore.hasMatchingMist(level,basin,id,.1),"source survived shutdown");
                MistFieldStore.addTimed(level,origin,water,8,level.getGameTime()+10);
                h.assertTrue(MistFieldStore.hasMatchingMist(level,basin,id,.1),"world to plot timed mist");
                h.succeed();
            } finally {
                for (int n = 1; n <= 5; n++) MistFieldStore.removeTimed(level,origin.east(64*n));
                MistFieldStore.removeTimed(level,origin);
                MistFieldStore.setActive(level,src,false,0);
                MistFieldStore.releaseReservation(level,basin);
                if (!a.removed()) a.remove();
                if (!b.removed()) b.remove();
            }
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100, batch = "factory_sphere")
    public static void sphereAndDrillTransactions(GameTestHelper h) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        var level=h.getLevel();
        var p=h.absolutePos(new BlockPos(4,32,4));
        var storm=AllayStormData.create(p,16384,1,2);
        var reserved=new java.util.BitSet();
        var w=new StormWarehouse(storm,reserved);
        var port=new StormWarehouse.Port(java.util.UUID.randomUUID(),1,0,0);
        for (int i=0;i<2;i++) {
            var drill=new StormDrillLoot(level,w,i,2,()->true);
            int[] ids={2*i,2*i+1};
            Runnable release=()->drill.release(ids,new java.util.BitSet(),Vec3.ZERO,(id,pos,r)->{});
            if (i==0) release.run();
            drill.offer(p,new ItemStack(Items.COBBLESTONE,40));
            drill.offer(p,new ItemStack(Items.COBBLESTONE,31));
            drill.complete(true);
            if (i==1) release.run();
            h.assertTrue(w.count(ids[0])==64 && w.count(ids[1])==7,"wrong ring credit");
        }
        var job=new StormWarehouse.Job(5,port,new ItemStack(Items.GRAVEL),64,false);
        var barrel=new net.neoforged.neoforge.items.ItemStackHandler(27);
        for (int i=1;i<=13;i++) barrel.insertItem(i,new ItemStack(Items.GRAVEL),false);
        h.assertTrue(!StormLogistics.allows(barrel,job,false),"fourteenth slot");
        var sphere=new StormSphere(w);
        h.assertTrue(StormSphere.SEATS.size()==186 && StormSphere.CELLS.size()==257
                && !StormGeodeAttack.crewReady(167,186) && StormGeodeAttack.crewReady(168,186),"lattice");
        var stack=new ItemStack(Items.AMETHYST_BLOCK,64);
        for (int i=4;i<=7;i++) w.receive(w.pickup(port,stack,i),port,stack);
        h.assertTrue(!sphere.reserve(),"256 accepted");
        w.receive(w.pickup(port,stack,8),port,stack);
        h.assertTrue(sphere.reserve() && sphere.materials.size()==5,"material lock");
        sphere.charge();
        sphere.cancel();
        sphere.cancel();
        h.assertTrue(w.total(Items.AMETHYST_BLOCK)==320 && reserved.cardinality()==9,"rollback");
        h.assertTrue(sphere.reserve(),"re-lock");
        var tag=sphere.manifest(1);
        var before = new net.minecraft.nbt.CompoundTag();
        storm.hands.write(before,level.registryAccess());
        h.assertTrue(StormGeodeSable.space(level,p),"no space");
        var body=StormGeodeSable.sphere(level,Vec3.atCenterOf(p));
        sphere.charge();
        sphere.commit(body.id());
        var after = new net.minecraft.nbt.CompoundTag();
        storm.hands.write(after,level.registryAccess());
        for (var saved : java.util.List.of(before,after)) {
            var restored=AllayStormData.create(p,16384,1,2);
            restored.hands.read(saved,level.registryAccess(),restored.count,restored.dead);
            var recovered=new StormWarehouse(restored,new java.util.BitSet());
            h.assertTrue(recovered.reconcile(tag,body.id(),1) && recovered.reconcile(tag,body.id(),1)
                    && recovered.available(Items.AMETHYST_BLOCK)==63,"mismatched reload credit");
        }

        sphere.cancel();
        h.assertTrue(w.total(Items.AMETHYST_BLOCK)==63 && w.reconcile(tag,body.id(),1)
                && !w.reconcile(tag,java.util.UUID.randomUUID(),1),"double-spend");
        h.assertTrue(body.blocks().size()==257 && level.isEmptyBlock(p)
                && body.position().distanceTo(Vec3.atCenterOf(p))<.01,"sphere position");
        var center=Vec3.atCenterOf(p);
        h.assertTrue(body.transform(Vec3.atCenterOf(body.plotAnchor())).distanceTo(center)<.01,"misaligned plot");
        var factory = new StormFactory(level,body,body.blocks());
        factory.logistics.tick(storm,w,reserved,(id,pos,r)->{},task->false);
        var flint=new ItemStack(Items.FLINT,63);
        var clay=new ItemStack(Items.CLAY_BALL,64);
        w.receive(w.pickup(port,flint,14),port,flint);
        w.receive(w.pickup(port,clay,15),port,clay);
        w.receive(w.pickup(port,clay,16),port,clay.copyWithCount(1));
        factory.logistics.discard(Items.FLINT,center);
        factory.logistics.discard(Items.CLAY_BALL,center);
        var drops=level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(p),e->e.getItem().is(Items.CLAY_BALL));
        h.assertTrue(w.available(Items.FLINT)==63 && w.available(Items.CLAY_BALL)==1
                && drops.size()==1 && drops.getFirst().getItem().getCount()==64,"mixed byproducts");
        drops.getFirst().discard();
        body.launchWhenReady(new Vec3(0,6,0),()->{});
        h.runAfterDelay(4,()->{
            try {
                h.assertTrue(!body.removed() && body.position().y>p.getY()+.5,"no impulse "+body.position()+" v "+body.velocity()+" origin "+p+" removed "+body.removed());
                h.succeed();
            } finally { if (!body.removed()) body.remove(); }
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 2000, batch = "factory_supply")
    public static void factorySupply(GameTestHelper h) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        var line = new Line(h,Mode.FIXED);
        line.auto = true;
        line.start();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100, batch = "factory_loot")
    public static void stormOnlyDrillLoot(GameTestHelper h) {
        var level = h.getLevel();
        var p = h.absolutePos(new BlockPos(3,3,3));
        var data = AllayStormData.create(p,16384,1,2);
        var w = new StormWarehouse(data,new java.util.BitSet());
        var drill = new StormDrillLoot(level,w,1,1,()->true);
        var decay = net.minecraft.world.level.GameRules.RULE_MOB_EXPLOSION_DROP_DECAY;
        var rule = level.getGameRules().getRule(decay);
        boolean initial = rule.get();
        try {
            rule.set(false,level.getServer());
            for (int i=0;i<2;i++) {
                level.setBlockAndUpdate(p,Blocks.STONE.defaultBlockState());
                boolean marked = i==0;
                var job = new StormBlast.BeamJob(level,Vec3.atCenterOf(p),5,p::equals,marked,null,
                        r -> { if (marked) drill.complete(r.accepted()); });
                if (i==0) job.drill=drill;
                h.assertTrue(job.drain(()->true) && level.isEmptyBlock(p),"fixture did not break stone");
                if (i==0) drill.release(new int[]{5},new java.util.BitSet(),Vec3.ZERO,(id,pos,r)->{});
                h.assertTrue(w.total(Items.COBBLESTONE)==1 && w.count(5)==1,"ordinary loot entered storage or missing drill loot");
            }
            h.succeed();
        } finally { rule.set(initial,level.getServer()); }
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100, batch = "factory_player")
    public static void playerPreemptsUncommittedMountain(GameTestHelper h) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        launch(h,true);
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100, batch = "factory_launch")
    public static void stormMountainLaunch(GameTestHelper h) { launch(h,false); }

    private static void launch(GameTestHelper h,boolean preempt) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        var level=h.getLevel();
        var p=h.absolutePos(new BlockPos(3,3,3));
        level.setBlockAndUpdate(p,Blocks.STONE.defaultBlockState());
        var storm=AllayStormData.create(p,16384,1,2);
        var reserved=new java.util.BitSet();
        var stock=new StormWarehouse(storm,reserved);
        var port=new StormWarehouse.Port(java.util.UUID.randomUUID(),1,0,0);
        var stack=new ItemStack(Items.AMETHYST_BLOCK,64);
        for (int i=0;i<5;i++) stock.receive(stock.pickup(port,stack,i),port,stack);
        var attack=new StormGeodeAttack(level);
        attack.navigation=new StormChase();
        attack.inventory=stock;
        var frames=new ArrayList<StormGeodePackets.Frame>();
        var observer=java.util.UUID.randomUUID();
        var ids=new java.util.concurrent.atomic.AtomicInteger();
        var ring=new StormRings();
        Runnable tick=()->attack.tick(storm,Vec3.atCenterOf(p.above(10)),java.util.List.of(),java.util.Set.of(observer),
                reserved,(id,from,r)->{},ring,ids::incrementAndGet,frames::add);
        for(int i=0;i<59;i++) attack.navigation.evidence(p);
        h.assertTrue(attack.navigation.mountain()==null,"early shot");
        attack.navigation.evidence(null);
        for(int i=0;i<60;i++) attack.navigation.evidence(p);
        tick.run();
        h.assertTrue(!frames.isEmpty() && frames.getLast().seats().size()==186 && reserved.cardinality()==186,"missing gather");
        var gather=frames.getLast();
        var bits=new java.util.BitSet();
        bits.set(5,172);
        attack.ready(observer,java.util.List.of(new StormGeodePackets.Arrival(gather.id(),gather.revision(),bits.toLongArray())));
        tick.run();
        h.assertTrue(stock.total(Items.AMETHYST_BLOCK)==320,"early debit");
        var player=new net.neoforged.neoforge.common.util.FakePlayer(level,
                new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(),"Fallback"));
        if (preempt) {
            player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            player.setPos(Vec3.atCenterOf(p.above(12)));
            level.addNewPlayer(player);
        }
        bits.set(172);
        attack.ready(observer,java.util.List.of(new StormGeodePackets.Arrival(gather.id(),gather.revision(),bits.toLongArray())));
        if (preempt) {
            try {
                attack.tick(storm,Vec3.atCenterOf(p.above(10)),java.util.List.of(player),java.util.Set.of(observer),
                        reserved,(id,from,r)->{},ring,ids::incrementAndGet,frames::add);
            } finally { level.removePlayerImmediately(player,net.minecraft.world.entity.Entity.RemovalReason.DISCARDED); }
        } else tick.run();
        var launch=frames.getLast();
        h.assertTrue(launch.phase()==StormGeodePackets.LAUNCH && stock.total(Items.AMETHYST_BLOCK)==63
                && reserved.cardinality()==1,"wrong debit or release");
        var body=StormGeodeSable.find(level,launch.body());
        h.assertTrue(StormGeodeFlight.Round.read(body.data())==(preempt ? StormGeodeFlight.Round.PLAYER
                : StormGeodeFlight.Round.MOUNTAIN),"priority");
        h.runAfterDelay(6,()->{
                h.assertTrue(body.armed && body.blocks().size()==257 && !body.data().getBoolean("PendingImpulse")
                        && body.position().distanceTo(launch.center())>.2,"launch did not move");
                var extension = body.plotAnchor().offset(5,0,0);
                level.setBlock(extension,Blocks.BARREL.defaultBlockState(),2);
                level.setBlock(extension.above(),Blocks.WATER.defaultBlockState(),2);
                level.setBlock(extension.east(),Blocks.OBSIDIAN.defaultBlockState(),2);
                h.assertTrue(body.blocks(true).size()==260,"plot extension missing");
                body.impact = body.position();
                int cells = StormBlastImpact.bodyCells;
                try {
                    StormBlastImpact.bodyCells = 0;
                    tick.run();
                    h.assertTrue(StormImpactGuard.blocked(level,extension) && !level.setBlock(extension.above(2),
                            Blocks.STONE.defaultBlockState(),2),"deferred plot unlocked");
                } finally { StormBlastImpact.bodyCells = cells; }
                h.runAfterDelay(8,()->{
                    try {
                        StormBlast.drain(level.getServer(),()->0);
                        h.assertTrue(body.removed() && StormGeodeSable.find(level,launch.body())==null,
                                body.removed() ? "plot registered" : "residual="+body.blocks(true).size()
                                +" loaded="+StormBlast.loaded(level,extension)+" pos="+extension+" guarded="+StormImpactGuard.blocked(level,extension));
                        h.succeed();
                    } finally {
                        if (!body.removed()) body.remove();
                        storm.active=false;
                        tick.run();
                    }
                });
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 2000, batch = "factory_reference")
    public static void factoryReference(GameTestHelper h) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        var line = new Line(h,Mode.FIXED);
        line.manual = true;
        line.start();
    }

    private static void run(GameTestHelper h, Mode mode) {
        if (mode != Mode.WORLD && !CreateManaIndustry.SABLE_ACTIVE) {
            h.succeed();
            return;
        }
        new Line(h, mode).start();
    }

    private static final class Line {
        final GameTestHelper h;
        final ServerLevel level;
        final Mode mode;
        final net.minecraft.world.level.block.Rotation turn;
        BlockPos origin;
        StormGeodeSable.Body body;
        Vec3 center;
        int ticks;
        boolean mist, translated, rotated;

        Line(GameTestHelper h, Mode mode) {
            this.h = h;
            this.level = h.getLevel();
            this.mode = mode;
            this.turn = net.minecraft.world.level.block.Rotation.values()[mode.ordinal()];
            origin = h.absolutePos(BlockPos.ZERO).offset(0,mode == Mode.WORLD ? 14 : 0,0);
        }

        BlockPos p(int x, int y, int z) {
            var corner = new BlockPos(7,0,7).rotate(turn);
            return origin.offset(Math.max(0,-corner.getX()),0,Math.max(0,-corner.getZ()))
                    .offset(new BlockPos(x,y,z).rotate(turn));
        }
        void put(int x, int y, int z, BlockState state) { level.setBlockAndUpdate(p(x,y,z), state); }

        void start() {
            var supports = new ArrayList<BlockPos>();
            for (int x = 0; x < 8; x++) for (int z = 0; z < 8; z++) supports.add(p(x,0,z));
            for (int y = 1; y <= 5; y++) supports.add(p(1,y,2));
            for (int x : new int[]{0,2}) supports.add(p(x,3,2));
            for (int y = 1; y <= 4; y++) supports.add(p(4,y,2));
            for (int y = 2; y <= 4; y++) supports.add(p(3,y,2));
            for (int x : new int[]{0,2,5,7}) supports.add(p(x,1,5));
            for (int x=5;x<=6;x++) for(int z=-3;z<=-1;z++) supports.add(p(x,0,z));
            for (var pos : supports) level.setBlockAndUpdate(pos, Blocks.AMETHYST_BLOCK.defaultBlockState());
            if (mode != Mode.WORLD) {
                body = StormGeodeSable.assemble(level, origin, supports);
                body.retain(true);
                origin = body.plotAnchor();
                body.control = step -> step.impulse(step.gravity.scale(-step.dt));
            }
            h.runAfterDelay(3, this::build);
        }

        void checkSearch() {
            var shell = body.blocks();
            var natural = new java.util.HashSet<>(shell);
            var mix = StormMachine.Kind.MIX;
            var mistKind = StormMachine.Kind.MIST;
            for (var required : java.util.List.of(java.util.List.of(StormMachine.Kind.CRUSH),
                    java.util.List.of(mix,mistKind),java.util.List.of(StormMachine.Kind.WASH),
                    java.util.List.of(StormMachine.Kind.SMELT))) {
                var search = new StormFactorySearch(level,body,shell,natural,java.util.Set.of(),required,java.util.List.of());
                java.util.List<StormMachine> plan = java.util.List.of();
                for (int i=0; i<100 && plan.isEmpty() && !search.done; i++) plan = search.step();
                h.assertTrue(plan.size() == required.size(), "missing machine candidates " + required);
                if (plan.size() == 2)
                    h.assertTrue(plan.getLast().reaches(plan.getFirst())
                            && !StormFactorySearch.conflicts(plan.getFirst(),plan.getLast()), "mist pair conflict");
            }
            var fan = new StormMachine(StormMachine.Kind.WASH,p(6,0,4),turn);
            var trench = fan.input;
            var state = level.getBlockState(trench);
            level.setBlockAndUpdate(trench,Blocks.AMETHYST_BLOCK.defaultBlockState());
            var air = new java.util.HashSet<>(fan.occupied());
            air.remove(trench);
            h.assertTrue(!fan.fits(level,body,air,natural,java.util.Set.of()),"allowed player excavation");
            natural.add(trench);
            h.assertTrue(!fan.fits(level,body,air,natural,java.util.Set.of()),"excavated natural surface");
            level.setBlockAndUpdate(trench,state);
        }

        boolean manual;
        int manualBlocks, manualGravel, manualSand, manualGlass;

        void replenish(IItemHandler handler, Item item) {
            if (count(handler,item)==0) ItemHandlerHelper.insertItemStacked(handler,new ItemStack(item,64),false);
        }

        void reference() {
            // Saturate each real stage independently. No intermediate scarcity or worker latency.
            ticks++;
            var input=items(1,5,1);
            var output=items(1,1,1);
            for (int i=0;i<output.getSlots();i++) {
                var s=output.extractItem(i,64,false);
                if (s.is(Items.GRAVEL)) manualGravel+=s.getCount();
                if (s.is(Items.SAND)) manualSand+=s.getCount();
            }
            if (count(input,Items.GRAVEL)+count(input,Items.COBBLESTONE)==0) {
                replenish(input,Items.COBBLESTONE);
                replenish(input,Items.GRAVEL);
            }
            for (int x : new int[]{1,6}) {
                var depot=items(x,1,4);
                var item=x==1 ? Items.SAND : Items.GRAVEL;
                if (count(depot,item)>0) continue;
                for (int i=0;i<depot.getSlots();i++) {
                    var s=depot.extractItem(i,64,false);
                    if (s.is(Items.GLASS)) manualGlass+=s.getCount();
                }
                replenish(depot,item);
            }
            var basin=(BasinBlockEntity)level.getBlockEntity(p(4,2,1));
            replenish(basin.getInputInventory(),Items.GLASS);
            replenish(basin.getInputInventory(),Items.IRON_NUGGET);
            for (int i=0;i<9;i++) manualBlocks+=basin.getOutputInventory().extractItem(i,64,false).getCount();
            if (ticks<1800) h.runAfterDelay(1,this::reference);
            else {
                body.remove();
                CreateManaIndustry.LOGGER.info("Factory reference: {} ticks, {} gravel, {} sand, {} glass, {} amethyst",
                        ticks,manualGravel,manualSand,manualGlass,manualBlocks);
                h.assertTrue(manualGravel>0 && manualSand>0 && manualGlass>0 && manualBlocks>0,"inactive reference");
                h.succeed();
            }
        }

        boolean auto;
        StormFactory factory;
        final java.util.BitSet reserved = new java.util.BitSet();
        final AllayStormData storm = AllayStormData.create(BlockPos.ZERO,16384,1,2);
        final StormWarehouse stock = new StormWarehouse(storm,reserved);
        final ArrayList<StormArrival.Dispatch> jobs = new ArrayList<>();

        void supply() {
            ticks++;
            stock.washer = true;
            stock.production.ticks++;
            if (ticks%4==0) {
                for (var task : jobs) {
                    Vec3 base=Vec3.atLowerCornerOf(body.plotAnchor());
                    task.work.finish(StormArrival.Result.ARRIVED,task.member,body.transform(base.add(task.localSeat)),
                            body.transform(base.add(task.localPort)));
                }
                jobs.clear();
            }
            factory.logistics.tick(storm,stock,reserved,(id,pos,r)->{},jobs::add);
            if (ticks<1800) {
                h.runAfterDelay(1,this::supply);
                return;
            }
            try {
                var b=(BasinBlockEntity)level.getBlockEntity(p(4,2,1));
                var stats=stock.production;
                h.assertTrue(stock.total(Items.AMETHYST_BLOCK)>=8,"Production stalled cobble="+stats.cobble
                        +" gravel="+stock.total(Items.GRAVEL)+" sand="+stock.total(Items.SAND)+" glass="+stock.total(Items.GLASS)
                        +" iron="+stock.total(Items.IRON_NUGGET)+" basin="+count(b.getInputInventory(),Items.GLASS)
                        +"/"+count(b.getInputInventory(),Items.IRON_NUGGET)+" dry="+stats.dry+" blocked="+stats.blocked);
                CreateManaIndustry.LOGGER.info("Factory supply {}",stats);
                h.succeed();
            } finally { if (!body.removed()) body.remove(); }
        }

        void build() {
            if (auto) factory = new StormFactory(level,body,body.blocks());
            if (mode == Mode.FIXED) checkSearch();
            layout(StormMachine.Kind.CRUSH, 1,3,2);
            layout(StormMachine.Kind.MIX, 4,1,2);
            layout(StormMachine.Kind.MIST, 5,0,-3);
            layout(StormMachine.Kind.SMELT, 1,0,4);
            layout(StormMachine.Kind.WASH, 6,0,4);
            h.assertTrue(level.getBlockEntity(p(4,1,1)) == null, "Empty burner already occupied");
            put(4,1,1, level.getBlockState(p(4,1,1)).setValue(AllayBurnerBlock.HEAT_LEVEL, AllayBurnerBlock.HeatLevel.IDLE));
            ((AllayBurnerBlockEntity) level.getBlockEntity(p(4,1,1))).bindStorm(7);
            if (auto) {
                var drill = new StormDrillLoot(level,stock,1,8,()->true);
                for (int i=0;i<8;i++) drill.offer(origin,new ItemStack(Items.COBBLESTONE,64));
                drill.complete(true);
                drill.release(new int[]{0,1,2,3,4,5,6,7},new java.util.BitSet(),Vec3.ZERO,(id,pos,r)->{});
                h.runAfterDelay(6,this::supply);
            } else if (manual) h.runAfterDelay(6,this::reference);
            else h.runAfterDelay(6, this::feed);
        }

        void layout(StormMachine.Kind kind, int x, int y, int z) {
            var machine = new StormMachine(kind, p(x,y,z), turn);
            if (auto) factory.machines.add(machine);
            machine.targets.forEach(level::setBlockAndUpdate);
            if (kind == StormMachine.Kind.MIST)
                h.assertTrue(machine.support.size()==4 && machine.targets.size()==77 && StormFactory.primeTank(level,machine),
                        "Mist tank did not form and fill");
            for (var station : machine.stations) if (station.sign() != 0)
                StormCrank.drive((HandCrankBlockEntity) level.getBlockEntity(station.port()),
                        station.sign() * AllConfigs.server().kinetics.maxRotationSpeed.get());
            h.assertTrue(machine.intact(level), "Invalid installation " + kind);
        }

        IItemHandler items(int x, int y, int z) {
            return level.getCapability(Capabilities.ItemHandler.BLOCK, p(x,y,z), Direction.UP);
        }

        void insert(IItemHandler inventory, Item item, int count) {
            h.assertTrue(ItemHandlerHelper.insertItemStacked(inventory, new ItemStack(item, count), false).isEmpty(),
                    "Rejected " + item);
        }

        void feed() {
            insert(items(1,5,1), Items.COBBLESTONE, 8);
            insert(items(1,5,1), Items.GRAVEL, 8);
            insert(items(1,1,4), Items.SAND, 8);
            insert(items(6,1,4), Items.GRAVEL, 16);
            if (body != null) center = body.position();
            tick();
        }

        void feedMixer() {
            var basin = (BasinBlockEntity) level.getBlockEntity(p(4,2,1));
            insert(basin.getInputInventory(), Items.GLASS, 32);
            insert(basin.getInputInventory(), Items.IRON_NUGGET, 1);
        }

        int count(IItemHandler handler, Item item) {
            int n = 0;
            for (int i = 0; i < handler.getSlots(); i++) {
                var stack = handler.getStackInSlot(i);
                if (stack.is(item)) n += stack.getCount();
            }
            return n;
        }

        void tick() {
            ticks++;
            if (body != null) {
                var container = SubLevelContainer.getContainer(level);
                var sub = (ServerSubLevel) container.getSubLevel(body.id());
                translated |= Math.abs(body.position().x - center.x) > 1;
                rotated |= Math.abs(sub.logicalPose().orientation().y()) > .25;
                var point = new Vector3d(center.x, center.y, center.z);
                if (mode == Mode.MOVING) point.x += 2 * Math.sin(ticks * .05);
                var turn = new Quaterniond().rotationY(mode == Mode.ROTATING ? ticks * .04 : 0);
                container.physicsSystem().getPipeline().teleport(sub, point, turn);
            }
            if (!mist && ((KineticAtomizerBlockEntity) level.getBlockEntity(p(6,1,-2))).isMistActive()) {
                mist = true;
                feedMixer();
            }
            var output = items(1,1,1);
            int gravel = count(output, Items.GRAVEL), sand = count(output, Items.SAND);
            int glass = count(items(1,1,4), Items.GLASS), wash = count(items(6,1,4), Items.GRAVEL);
            int blocks = count(((BasinBlockEntity) level.getBlockEntity(p(4,2,1))).getOutputInventory(), Items.AMETHYST_BLOCK);
            if (mist && gravel == 8 && sand == 8 && glass == 8 && wash == 0 && blocks == 8) {
                h.assertTrue(translated == (mode == Mode.MOVING) && rotated == (mode == Mode.ROTATING),
                        mode + " unexpected pose: translated=" + translated + " rotated=" + rotated);
                var controller = level.getBlockState(p(1,3,1));
                h.assertTrue(controller.getValue(CrushingWheelControllerBlock.VALID)
                        && controller.getValue(BlockStateProperties.FACING) == Direction.DOWN, "invalid wheel pair");
                int rpm = AllConfigs.server().kinetics.maxRotationSpeed.get()
                        * -turn.rotate(Direction.NORTH).getAxisDirection().getStep();
                h.assertTrue(((KineticBlockEntity) level.getBlockEntity(p(0,3,1))).getSpeed() == -rpm
                        && ((KineticBlockEntity) level.getBlockEntity(p(2,3,1))).getSpeed() == rpm, "wheel speed");
                for (int x : new int[]{1,6}) {
                    var fan = (EncasedFanBlockEntity) level.getBlockEntity(p(x,1,6));
                    h.assertTrue(fan.getAirFlowDirection() == turn.rotate(Direction.NORTH), "inward fan");
                }
                var burner = (AllayBurnerBlockEntity)level.getBlockEntity(p(4,1,1));
                h.assertTrue(burner.stormBound() && burner.capturedAllay()==null && !burner.isCreative(),"wrong burner identity");
                burner.releaseStorm();
                h.assertTrue(level.getBlockEntity(p(4,1,1)) == null && level.getBlockState(p(4,1,1))
                        .getValue(AllayBurnerBlock.HEAT_LEVEL)==AllayBurnerBlock.HeatLevel.NONE,"heat retained");
                if (body != null) body.remove();
                h.succeed();
                return;
            }
            if (ticks >= 440) {
                var speeds = new ArrayList<Float>();
                for (var pos : new BlockPos[]{p(0,3,1),p(2,3,1),p(5,1,-2),p(6,1,-2),p(4,4,1),p(1,1,6)})
                    speeds.add(((KineticBlockEntity) level.getBlockEntity(pos)).getSpeed());
                if (body != null) body.remove();
                h.fail(mode + " speeds=" + speeds + " gravel/sand/glass/unwashed/amethyst=" +
                        gravel + "/" + sand + "/" + glass + "/" + wash + "/" + blocks + " mist=" + mist);
                return;
            }
            h.runAfterDelay(1, this::tick);
        }
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100, batch = "factory_deadline")
    public static void playerSphereTimeoutReleasesMaterials(GameTestHelper h) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { h.succeed(); return; }
        var level=h.getLevel();
        var p=h.absolutePos(new BlockPos(3,3,3));
        var storm=AllayStormData.create(p,16384,1,2);
        var reserved=new java.util.BitSet();
        var stock=new StormWarehouse(storm,reserved);
        var port=new StormWarehouse.Port(java.util.UUID.randomUUID(),1,0,0);
        var stack=new ItemStack(Items.AMETHYST_BLOCK,64);
        for (int i=0;i<5;i++) stock.receive(stock.pickup(port,stack,i),port,stack);
        var attack=new StormGeodeAttack(level);
        attack.inventory=stock;
        var player=new net.neoforged.neoforge.common.util.FakePlayer(level,
                new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(),"Deadline"));
        player.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        player.setPos(Vec3.atCenterOf(p.above(12)));
        level.addNewPlayer(player);
        var ids=new java.util.concurrent.atomic.AtomicInteger();
        var ring=new StormRings();
        var observers=java.util.Set.of(java.util.UUID.randomUUID());
        var frames=new ArrayList<StormGeodePackets.Frame>();
        try {
            for (int i=0;i<=StormGeodeAttack.PLAYER_GATHER_TIMEOUT;i++) {
                attack.tick(storm,Vec3.atCenterOf(p.above(10)),i==0 ? java.util.List.of(player) : java.util.List.of(),
                        observers,reserved,(id,from,r)->{},ring,ids::incrementAndGet,frames::add);
                stock.compact();
                if (i==0) h.assertTrue(stock.available(Items.AMETHYST_BLOCK)==0
                        && reserved.cardinality()==186,"player gather missing");
            }
            h.assertTrue(stock.available(Items.AMETHYST_BLOCK)==320 && reserved.cardinality()==5
                    && attack.stats.get(StormAttackStats.Reason.GATHER_TIMEOUT)==1
                    && frames.stream().noneMatch(f->f.phase()==StormGeodePackets.LAUNCH),"timeout leaked or launched");
            attack.tick(storm,Vec3.atCenterOf(p.above(10)),java.util.List.of(player),observers,
                    reserved,(id,from,r)->{},ring,ids::incrementAndGet,frames::add);
            h.assertTrue(reserved.cardinality()==186,"could not reserve again");
            attack.tick(storm,Vec3.atCenterOf(p.above(10)),java.util.List.of(),java.util.Set.of(),
                    reserved,(id,from,r)->{},ring,ids::incrementAndGet,frames::add);
            h.assertTrue(stock.available(Items.AMETHYST_BLOCK)==320 && reserved.cardinality()==5,
                    "no observer left but player sphere still locked");
        } finally {
            attack.stopStorm(StormIdentity.of(level,storm),reserved,f->{});
            level.removePlayerImmediately(player,net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
        }
        h.succeed();
    }
}
