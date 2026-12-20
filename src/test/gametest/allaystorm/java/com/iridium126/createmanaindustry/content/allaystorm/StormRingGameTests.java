package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import com.mojang.authlib.GameProfile;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket.Frame;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import static com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry.*;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormRingGameTests {
    private static final Vec3 EAST = new Vec3(1, 0, 0);

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void beamPenetratesPlayersOnlyOnce(GameTestHelper helper) throws ReflectiveOperationException {
        var level = helper.getLevel();
        var startBlock=helper.absolutePos(new BlockPos(1,20,1)).atY(200);
        for(int i=0;i<=48;i++)level.setBlock(startBlock.east(i),Blocks.AIR.defaultBlockState(),2);
        Vec3 origin = Vec3.atCenterOf(startBlock);
        var first = player(level,"StormBeamFirst");
        var second = player(level,"StormBeamSecond");
        try {
            var protection = net.minecraft.server.level.ServerPlayer.class.getDeclaredField("spawnInvulnerableTime");
            protection.setAccessible(true);
            protection.setInt(first, 0);
            protection.setInt(second, 0);
            first.setPos(origin.add(2, -.5, 0));
            second.setPos(origin.add(6, -.5, 0));
            long start = level.getGameTime();
            var beam = new StormRingBeam(level, origin, EAST, start);
            helper.assertTrue(beam.shot.distance()==48, "Open beam lost its 48-block range");
            var removed = new ArrayList<BlockPos>();
            beam.advance(level, start+1, removed);
            helper.assertTrue(first.getHealth()<20 && second.getHealth()==20, "Head did not advance by three blocks");
            float remaining=first.getHealth();
            first.invulnerableTime=0;
            first.setPos(origin.add(4, -.5, 0));
            beam.advance(level, start+2, removed);
            helper.assertTrue(first.getHealth()==remaining && second.getHealth()<20, "Beam stopped at a player or hit a player twice");
        } finally {
            level.removePlayerImmediately(first, Entity.RemovalReason.DISCARDED);
            level.removePlayerImmediately(second, Entity.RemovalReason.DISCARDED);
        }
        helper.succeed();
    }

    private static FakePlayer player(ServerLevel level,String name) {
        var player=new FakePlayer(level,new GameProfile(UUID.randomUUID(),name)){
            @Override public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource source){return false;}
        };
        player.setGameMode(GameType.SURVIVAL);
        level.addNewPlayer(player);
        return player;
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void beamStopsAtBlockAndExplodesOnce(GameTestHelper helper) {
        var level = helper.getLevel();
        var wall = helper.absolutePos(new BlockPos(6, 30, 4));
        level.setBlockAndUpdate(wall, Blocks.WHITE_WOOL.defaultBlockState());
        Vec3 origin = Vec3.atCenterOf(wall.west(5));
        long now = level.getGameTime();
        var beam = new StormRingBeam(level, origin, EAST, now);
        helper.assertTrue(beam.shot.face()==net.minecraft.core.Direction.WEST && Math.abs(beam.shot.distance()-4.5)<.01,
                "Beam did not clip to the first collision face");
        var blasts = new int[1];
        Consumer<ExplosionEvent.Detonate> listener = event -> {
            if (event.getLevel()==level) blasts[0]++;
        };
        var removed = new ArrayList<BlockPos>();
        NeoForge.EVENT_BUS.addListener(listener);
        try {
            beam.advance(level,now+1,removed);
            helper.assertTrue(blasts[0]==0, "Blast ran ahead of the beam");
            beam.advance(level,now+2,removed);
            beam.advance(level,now+3,removed);
        } finally {
            NeoForge.EVENT_BUS.unregister(listener);
        }
        helper.assertTrue(blasts[0]==1 && removed.contains(wall) && level.isEmptyBlock(wall),
                "Expected one vanilla blast and the actual destroyed-cell delta");
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void blastHonorsGriefingAndProtection(GameTestHelper helper) {
        var level = helper.getLevel();
        var block = helper.absolutePos(new BlockPos(3, 30, 4));
        level.setBlockAndUpdate(block, Blocks.WHITE_WOOL.defaultBlockState());
        Vec3 point=Vec3.atCenterOf(block).add(-.5,0,0);
        var griefing=level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING);
        boolean previous=griefing.get();
        griefing.set(false,level.getServer());
        try {
            helper.assertTrue(StormBlast.explode(level, point).isEmpty() && !level.isEmptyBlock(block), "mobGriefing=false damaged terrain");
        } finally {
            griefing.set(previous,level.getServer());
        }
        Consumer<ExplosionEvent.Detonate> protect = event -> {
            if(event.getLevel()==level) event.getAffectedBlocks().remove(block);
        };
        NeoForge.EVENT_BUS.addListener(protect);
        try {
            helper.assertTrue(StormBlast.explode(level, point).isEmpty() && !level.isEmptyBlock(block), "Filtered block appeared in the edit delta");
        } finally {
            NeoForge.EVENT_BUS.unregister(protect);
        }
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void blastCapturesDependentBlockRemoval(GameTestHelper helper) {
        var level = helper.getLevel();
        var lower = helper.absolutePos(new BlockPos(3, 30, 4)).atY(200);
        var upper = lower.above();
        var door = Blocks.OAK_DOOR.defaultBlockState();
        level.setBlock(lower.below(), Blocks.BEDROCK.defaultBlockState(), 2);
        level.setBlock(lower, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER), 2);
        level.setBlock(upper, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), 2);
        Consumer<ExplosionEvent.Detonate> directHitOnly = event -> {
            if (event.getLevel() == level) event.getAffectedBlocks().removeIf(pos -> !pos.equals(lower));
        };
        NeoForge.EVENT_BUS.addListener(directHitOnly);
        try {
            var removed = StormBlast.explode(level, Vec3.atCenterOf(lower));
            helper.assertTrue(level.isEmptyBlock(upper) && removed.contains(lower) && removed.contains(upper),
                    "Blast missed the collision loss from a neighbor update");
        } finally {
            NeoForge.EVENT_BUS.unregister(directHitOnly);
        }
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void stormBlastReportsItsOwnTerrainFootprint(GameTestHelper helper) {
        var level=helper.getLevel();
        var first=helper.absolutePos(new BlockPos(3,45,4));
        var second=first.east(24);
        var a=new ArrayList<BlockPos>();
        var b=new ArrayList<BlockPos>();
        for(int x=-4;x<=4;x++)for(int y=-2;y<=2;y++)for(int z=-4;z<=4;z++){
            if(x<0)continue;
            var state=(x+7*y+5*z)%5==0?Blocks.COBBLESTONE.defaultBlockState():Blocks.WHITE_WOOL.defaultBlockState();
            var left=first.offset(x,y,z);var right=second.offset(x,y,z);
            level.setBlock(left,state,2);level.setBlock(right,state,2);
            a.add(left);b.add(right);
        }
        var origin=Vec3.atCenterOf(first).add(-.5001,0,0);
        level.random.setSeed(6412);
        level.explode(null,origin.x,origin.y,origin.z,5,false,net.minecraft.world.level.Level.ExplosionInteraction.MOB);
        level.random.setSeed(6412);
        var removed=StormBlast.explode(level,origin.add(24,0,0));
        helper.assertTrue(!removed.isEmpty(),"Storm explosion did not reach the test wall");
        for(int i=0;i<a.size();i++){
            helper.assertTrue(removed.contains(b.get(i))==level.isEmptyBlock(b.get(i)),"Reported edit differs from completed explosion");
        }
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void ringBeamBlastOnlyRefillsWithWater(GameTestHelper helper) {
        var level = helper.getLevel();
        var point = helper.absolutePos(new BlockPos(3, 50, 4));
        for (var fluid : List.of(Blocks.WATER, Blocks.LAVA)) {
            BlockPos terrain = fluid == Blocks.WATER ? point : point.east(20);
            level.setBlock(terrain, Blocks.WHITE_WOOL.defaultBlockState(), 2);
            level.setBlock(terrain.above(), fluid.defaultBlockState(), 2);
            var removed = StormBlast.explodeBeam(level, hit(terrain));
            helper.assertTrue(removed.contains(terrain), "Fluid stopped the blast");
            if (fluid == Blocks.WATER) helper.assertTrue(level.getFluidState(terrain).isSource(), "Missing water source");
            else helper.assertTrue(level.isEmptyBlock(terrain), "The beam refilled its crater with lava");
        }
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void beamBreaksOneDirectObsidianAndReachesTheBlockBehindIt(GameTestHelper helper) {
        var level = helper.getLevel();
        var direct = helper.absolutePos(new BlockPos(3, 52, 4)).atY(224);
        var other = direct.north();
        var behind = direct.east();
        level.setBlock(direct, Blocks.OBSIDIAN.defaultBlockState(), 2);
        level.setBlock(other, Blocks.OBSIDIAN.defaultBlockState(), 2);
        level.setBlock(behind, Blocks.WHITE_WOOL.defaultBlockState(), 2);
        long now = level.getGameTime();
        var beam = new StormRingBeam(level, Vec3.atCenterOf(direct.west(3)), EAST, now);
        var removed = new ArrayList<BlockPos>();
        beam.advance(level, now + 20, removed);
        helper.assertTrue(removed.contains(direct) && level.isEmptyBlock(direct), "Direct obsidian survived");
        helper.assertTrue(removed.contains(behind) && level.isEmptyBlock(behind), "Blast did not cross the direct hit");
        helper.assertTrue(!removed.contains(other) && level.getBlockState(other).is(Blocks.OBSIDIAN),
                "A neighboring obsidian block got the direct-hit exception");
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void directObsidianHonorsProtectionAndDoesNotBreakAReplacement(GameTestHelper helper) {
        var level = helper.getLevel();
        var protectedPos = helper.absolutePos(new BlockPos(4, 54, 4)).atY(226);
        var changed = protectedPos.east(12);
        level.setBlock(protectedPos, Blocks.OBSIDIAN.defaultBlockState(), 2);
        level.setBlock(changed, Blocks.OBSIDIAN.defaultBlockState(), 2);
        var griefing = level.getGameRules().getRule(GameRules.RULE_MOBGRIEFING);
        boolean wasGriefing = griefing.get();
        griefing.set(false, level.getServer());
        try {
            helper.assertTrue(StormBlast.explodeBeam(level, hit(protectedPos)).isEmpty()
                    && level.getBlockState(protectedPos).is(Blocks.OBSIDIAN), "Direct obsidian bypassed mob griefing");
        } finally {
            griefing.set(wasGriefing, level.getServer());
        }
        Consumer<ExplosionEvent.Detonate> changeTerrain = event -> {
            if (event.getLevel() != level) return;
            event.getAffectedBlocks().remove(protectedPos);
            if (event.getAffectedBlocks().contains(changed))
                level.setBlock(changed, Blocks.WHITE_WOOL.defaultBlockState(), 2);
        };
        NeoForge.EVENT_BUS.addListener(changeTerrain);
        try {
            helper.assertTrue(StormBlast.explodeBeam(level, hit(protectedPos)).isEmpty()
                    && level.getBlockState(protectedPos).is(Blocks.OBSIDIAN), "Explosion protection was bypassed");
            helper.assertTrue(!StormBlast.explodeBeam(level, hit(changed)).contains(changed)
                    && level.getBlockState(changed).is(Blocks.WHITE_WOOL), "Direct-hit exception broke a replacement");
        } finally {
            NeoForge.EVENT_BUS.unregister(changeTerrain);
        }
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void directObsidianCannotBypassTheDrillMask(GameTestHelper helper) {
        var level = helper.getLevel();
        var direct = helper.absolutePos(new BlockPos(3, 53, 4)).atY(228);
        level.setBlock(direct, Blocks.OBSIDIAN.defaultBlockState(), 2);
        var results = new ArrayList<StormBlast.Result>();
        StormBlast.enqueueBeam(level, hit(direct), pos -> !pos.equals(direct), true, results::add);
        helper.succeedWhen(() -> {
            StormBlast.drain(level);
            helper.assertTrue(results.size() == 1, "Drill blast did not finish");
            helper.assertTrue(!results.getFirst().removed().contains(direct)
                    && level.getBlockState(direct).is(Blocks.OBSIDIAN), "Direct obsidian bypassed the drill mask");
        });
    }

    private static BlockHitResult hit(BlockPos block) {
        return new BlockHitResult(Vec3.atCenterOf(block).add(-.5, 0, 0), Direction.WEST, block, false);
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void stormBlastMatchesVanillaEntityDamageAndKnockback(GameTestHelper helper) {
        var level = helper.getLevel();
        var a = Vec3.atCenterOf(helper.absolutePos(new BlockPos(0, 25, 0)).atY(220));
        var b = a.add(32, 0, 0);
        var first = net.minecraft.world.entity.EntityType.PIG.create(level);
        var second = net.minecraft.world.entity.EntityType.PIG.create(level);
        if (first == null || second == null) throw new IllegalStateException("Pig fixtures unavailable");
        level.getChunkAt(BlockPos.containing(a));
        level.getChunkAt(BlockPos.containing(b));
        first.setPos(a.add(7, 0, 0));
        second.setPos(b.add(7, 0, 0));
        first.setNoAi(true);
        second.setNoAi(true);
        level.addFreshEntity(first);
        level.addFreshEntity(second);
        try {
            level.explode(null, a.x, a.y, a.z, 5, false, net.minecraft.world.level.Level.ExplosionInteraction.MOB);
            StormBlast.explode(level, b);
            helper.assertTrue(first.getHealth() < first.getMaxHealth(), "The vanilla control took no damage");
            helper.assertTrue(first.getHealth() == second.getHealth(), "Explosion damage differs from vanilla");
            helper.assertTrue(first.getDeltaMovement().distanceTo(second.getDeltaMovement()) < 1e-6,
                    "Explosion knockback differs from vanilla");
        } finally {
            first.discard();
            second.discard();
        }
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void simultaneousRingsReserveAndRetireIndependently(GameTestHelper helper) {
        var level=helper.getLevel();
        var origin=helper.absolutePos(new BlockPos(3,36,4));
        var first=player(level,"StormFirstRing");
        var second=player(level,"StormSecondRing");
        try {
            first.setPos(Vec3.atCenterOf(origin));second.setPos(Vec3.atCenterOf(origin.east()));
            var data=AllayStormData.create(origin,128,level.getGameTime(),17);
            var center=Vec3.atCenterOf(origin.above(30));
            var reserved=new StormMemberRegistry();for(int i=0;i<5;i++)reserved.hold(i);
            var attacks=new StormRings();
            var nextId=new java.util.concurrent.atomic.AtomicInteger();
            var players=List.<net.minecraft.server.level.ServerPlayer>of(first,second);
            var packets=new ArrayList<com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket>();
            attacks.tick(level,data,center,players,players,reserved,(m,point,margin)->{},
                    StormNearbyRoster.lazy(data,center,level.getGameTime()+4,reserved.mask()),
                    nextId::incrementAndGet,packets::add);
            helper.assertTrue(attacks.active()==2&&reserved.mask().cardinality()==37&&packets.getFirst().frames().size()==2,
                    "Both independent rings should reserve disjoint 16-member groups");
            int member=packets.getFirst().frames().getFirst().roster()[0];
            attacks.dead(member,reserved);
            helper.assertTrue(reserved.mask().cardinality()==36&&!reserved.get(member),"Dead ring member did not release");
            attacks.tick(level,data,center,players,List.of(),reserved,(m,point,margin)->{},
                    ()->{throw new AssertionError("No candidate search expected");},
                    nextId::incrementAndGet,packets::add);
            helper.assertTrue(attacks.active()==2,"A single ring member death aborted the ring");
            attacks.tick(level,data,center,List.of(),List.of(),reserved,(m,point,margin)->{},
                    ()->{throw new AssertionError("No candidate search expected");},
                    nextId::incrementAndGet,packets::add);
            helper.assertTrue(attacks.active()==0&&reserved.mask().cardinality()==5&&packets.getLast().frames().size()==2,
                    "Target departure did not release only the two ring rosters");
        } finally {
            level.removePlayerImmediately(first,Entity.RemovalReason.DISCARDED);
            level.removePlayerImmediately(second,Entity.RemovalReason.DISCARDED);
        }
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=240)
    public static void drillsShareGatherAndCruiseWithAttacks(GameTestHelper helper) {
        var level = helper.getLevel();
        var block = helper.absolutePos(new BlockPos(3, 0, 3)).atY(254);
        var secondBlock = block.east(5);
        var point = Vec3.atCenterOf(block);
        var mouth = point.add(2, 2, 0);
        var center = mouth.add(0, 56, 0);
        for (int x = (block.getX()-12)>>4; x <= (block.getX()+12)>>4; x++)
            for (int z = (block.getZ()-12)>>4; z <= (block.getZ()+12)>>4; z++) level.getChunk(x,z);
        level.setBlockAndUpdate(block, Blocks.WHITE_WOOL.defaultBlockState());
        level.setBlockAndUpdate(secondBlock, Blocks.WHITE_WOOL.defaultBlockState());
        var player = player(level, "StormRingSharedFlight");
        player.setNoGravity(true);
        var playerPosition = point.add(-6, 1, 0);
        player.setPos(playerPosition);
        var data = AllayStormData.create(block, 256, level.getGameTime(), 17);
        var reserved = new StormMemberRegistry();
        var rings = new StormRings();
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        var first = new java.util.HashMap<Integer, Frame>();
        var atHold = new java.util.HashMap<Integer, Frame>();
        var fired = new java.util.HashMap<Integer, Frame>();
        var reports = new java.util.HashMap<Integer, Long>();
        var observers = List.<net.minecraft.server.level.ServerPlayer>of(player);
        var order = new StormDrillOrder(mouth, 9);
        Consumer<com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket> check = packet -> {
            for (Frame frame : packet.frames()) {
                if (frame.phase() == GATHER) {
                    if (frame.excavation() && first.values().stream().noneMatch(Frame::excavation)) {
                        helper.assertTrue(order.priority(block) == order.columns().size() - 1,
                                "The first drill followed insertion order instead of the shaft's five-block scan");
                        helper.assertTrue(order.priority(secondBlock) < order.priority(block),
                                "The next separated column was not ahead of the just-dispatched column");
                    }
                    first.put(frame.id(), frame);
                    helper.assertTrue(frame.roster().length == MEMBERS, "Incomplete initial ring crew");
                    var displacement = frame.center().subtract(center);
                    helper.assertTrue(Math.abs(displacement.horizontalDistance() - StormRingOrbit.radius(data.count)) < 1e-6,
                            "An assembly center left the shared orbit");
                    double tier = (-displacement.y - StormRingOrbit.CENTER_DROP) / StormRingOrbit.TIER_SPACING;
                    helper.assertTrue(Math.abs(tier - Math.rint(tier)) < 1e-6 && tier >= 0 && tier < StormRingOrbit.MAX_TIERS,
                            "An assembly center left the shared vertical tiers");
                }
                if (frame.phase() == APPROACH) {
                    var gather = first.get(frame.id());
                    helper.assertTrue(gather != null && packet.tick() > gather.startTick(), "Skipped timed assembly");
                    helper.assertTrue(frame.velocity().length() <= StormMotion.CRUISE + 1e-5, "Approach exceeded the shared speed");
                }
                if (frame.phase() == HOLDING) {
                    if (atHold.putIfAbsent(frame.id(), frame) == null && frame.excavation())
                        rings.ready(packet.tick(), APPROACH, new int[]{frame.id()});
                    if (!frame.excavation()) continue;
                    long start = reports.computeIfAbsent(frame.id(), unused -> packet.tick());
                    if (packet.tick() >= start + 4) rings.ready(packet.tick(), HOLDING, new int[]{frame.id()});
                }
                if (frame.phase() == FIRING && frame.excavation()) {
                    helper.assertTrue(packet.tick() > reports.get(frame.id()) + 4, "An approach report fired the ring");
                    helper.assertTrue(frame.shot().distance() >= 35 && frame.shot().distance() <= 44,
                            "Expected a long drill beam, got " + frame.shot().distance());
                    helper.assertTrue(-frame.axis().y >= Math.sqrt(3)*.5-1e-6, "Invalid drill beam inclination");
                    fired.put(frame.id(), frame);
                }
            }
        };
        for (BlockPos target : List.of(secondBlock, block))
            rings.drill(new StormRingDrill(1, target, mouth, 9, () -> true, target::equals, ignored -> {}, order));
        rings.tick(level,data,center,observers,observers,reserved,(m,point1,margin)->{},
                StormNearbyRoster.lazy(data,center,level.getGameTime()+4,reserved.mask()),ids::incrementAndGet,check);
        helper.runAtTickTime(239, () -> level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED));
        helper.succeedWhen(() -> {
            player.setPos(playerPosition);
            long now = level.getGameTime();
            rings.tick(level,data,center,observers,List.of(),reserved,(m,point1,margin)->{},
                    StormNearbyRoster.lazy(data,center,now+4,reserved.mask()),ids::incrementAndGet,check);
            helper.assertTrue(fired.size()==2, "Both drill rings must reach and fire from separate stations");
            var shots = fired.values().iterator();
            helper.assertTrue(shots.next().center().distanceTo(shots.next().center()) >= 6-1e-6,
                    "Two drill stations were reserved within six blocks");
            var attack = atHold.values().stream().filter(frame -> !frame.excavation()).findFirst();
            helper.assertTrue(attack.isPresent(), "Attack ring did not reach its station");
            helper.assertTrue(Math.abs(attack.get().center().distanceTo(player.getBoundingBox().getCenter())-24)<1e-5,
                    "Attack ring lost its 24-block station");
            level.removePlayerImmediately(player,Entity.RemovalReason.DISCARDED);
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 20)
    public static void drillFiresThroughMissingTargetToActualImpact(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos planned = helper.absolutePos(new BlockPos(4, 1, 4)).atY(245);
        BlockPos actual = planned.below(4);
        Vec3 origin = Vec3.atCenterOf(planned.above(10));
        level.setBlockAndUpdate(planned, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(actual, Blocks.WHITE_WOOL.defaultBlockState());
        long now = level.getGameTime();
        var beam = new StormRingBeam(level, origin, new Vec3(0,-1,0), now, true);
        var impacts = new ArrayList<BlockHitResult>();
        beam.advance(level, now + 20, impacts::add);
        beam.advance(level, now + 21, impacts::add);
        helper.assertTrue(impacts.size() == 1 && impacts.getFirst().getBlockPos().equals(actual)
                        && Math.abs(impacts.getFirst().getLocation().y - actual.getY() - 1) < 1e-6,
                "The actual first collision must be used exactly once");
        level.setBlockAndUpdate(actual, Blocks.AIR.defaultBlockState());
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 20)
    public static void ringSearchRoutesAroundASweptVolumeObstacle(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos wall = helper.absolutePos(new BlockPos(3, 1, 3)).atY(235);
        Vec3 from = Vec3.atCenterOf(wall.west(8)), to = Vec3.atCenterOf(wall.east(8));
        for (int x = (wall.getX()-16)>>4; x <= (wall.getX()+16)>>4; x++)
            for (int z = (wall.getZ()-16)>>4; z <= (wall.getZ()+16)>>4; z++) level.getChunk(x,z);
        for (BlockPos part : BlockPos.betweenClosed(wall.offset(0,-3,-3),wall.offset(0,3,3)))
            level.setBlockAndUpdate(part, Blocks.STONE.defaultBlockState());
        var terrain = new StormRingNavigation.Terrain(level);
        helper.assertFalse(StormRingNavigation.clear(terrain, from, to), "The ring envelope crossed the wall");
        var search = new StormRingNavigation.Search(from, to, StormRingNavigation.ATTACK_MARGIN);
        for (int i = 0; i < 64 && !search.advance(terrain, 32); i++) {}
        helper.assertTrue(search.route().size() > 1 && search.route().getLast().equals(to), "No detour reached the goal");
        Vec3 previous = from;
        for (Vec3 waypoint : search.route()) {
            helper.assertTrue(StormRingNavigation.clear(terrain, previous, waypoint), "A simplified edge crossed terrain");
            previous = waypoint;
        }
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100)
    public static void coldTerrainEstimationDoesNotLoadChunks(GameTestHelper helper) {
        var level = helper.getLevel();
        int x = 1048576, z = 1048576;
        var terrain = new StormTerrainHeight(level);
        helper.succeedWhen(() -> {
            terrain.begin(level.getGameTime());
            int height = terrain.height(x,z);
            terrain.submit();
            helper.assertTrue(level.getChunkSource().getChunkNow(x>>4,z>>4) == null, "Height estimation loaded a chunk");
            helper.assertTrue(height != StormTerrainHeight.UNKNOWN, "No asynchronous base height yet");
            terrain.clear();
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 20)
    public static void chaseScoresActualHexMediaWithoutConsumingIt(GameTestHelper helper) {
        var level = helper.getLevel();
        var near = player(level, "StormMediaNear");
        var far = player(level, "StormMediaFar");
        Vec3 center = helper.absoluteVec(new Vec3(3, 2, 3));
        try {
            near.setPos(center);
            far.setPos(center.add(12,0,0));
            var one = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.AMETHYST_SHARD,1);
            var more = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.AMETHYST_SHARD,8);
            near.getInventory().items.set(0,one);
            far.getInventory().offhand.set(0,more);
            var expected = net.neoforged.fml.ModList.get().isLoaded("hexcasting") ? far : near;
            helper.assertTrue(StormChase.pick(List.of(near,far),near.getUUID(),center) == expected,
                    "Storm pursuit did not use the expected media or distance score");
            helper.assertTrue(one.getCount() == 1 && more.getCount() == 8, "Media scoring consumed a stack");
            far.setGameMode(GameType.CREATIVE);
            helper.assertTrue(StormChase.pick(List.of(near,far),far.getUUID(),center) == near,
                    "Creative player was eligible for pursuit");
        } finally {
            level.removePlayerImmediately(near, Entity.RemovalReason.DISCARDED);
            level.removePlayerImmediately(far, Entity.RemovalReason.DISCARDED);
        }
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100)
    public static void arrivingObserverRestartsAnUnfiredLogicalRingAsAVisibleGather(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos block = helper.absolutePos(new BlockPos(3, 1, 3)).atY(240);
        Vec3 target = Vec3.atCenterOf(block), center = target.add(0,78,0);
        for (int x = (block.getX()-8)>>4; x <= (block.getX()+8)>>4; x++)
            for (int z = (block.getZ()-8)>>4; z <= (block.getZ()+8)>>4; z++) level.getChunk(x,z);
        level.setBlockAndUpdate(block, Blocks.WHITE_WOOL.defaultBlockState());
        var player = player(level, "StormRingHandoff");
        player.setPos(center);
        player.setNoGravity(true);
        var data = AllayStormData.create(block, 256, level.getGameTime(), 17);
        var reserved = new StormMemberRegistry();
        var rings = new StormRings();
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        var visible = new java.util.concurrent.atomic.AtomicBoolean();
        var arrived = new java.util.concurrent.atomic.AtomicBoolean();
        rings.drill(new StormRingDrill(1,block,target.add(0,2,0),9,()->true,block::equals,result->{}));
        helper.succeedWhen(() -> {
            long now = level.getGameTime();
            var observers = arrived.get() ? List.<net.minecraft.server.level.ServerPlayer>of(player)
                    : List.<net.minecraft.server.level.ServerPlayer>of();
            rings.tick(level,data,center,observers,List.of(),reserved,(m,p,margin)->{},
                    StormNearbyRoster.lazy(data,center,now+4,reserved.mask()),ids::incrementAndGet,packet -> {
                        for (var frame : packet.frames()) if (frame.excavation() && frame.phase() == GATHER)
                            visible.set(true);
                    });
            if (!arrived.get() && rings.active() > 0) {
                helper.assertTrue(rings.snapshot(StormIdentity.of(level,data),now) == null, "Logical ring leaked into snapshot");
                helper.assertTrue(reserved.mask().cardinality() == MEMBERS, "Logical ring used a different crew quota");
                arrived.set(true);
            }
            helper.assertTrue(visible.get(), "Observer did not trigger a visible gather");
            helper.assertTrue(reserved.mask().cardinality() == MEMBERS, "Handoff leaked the first crew");
            level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        });
    }

    @GameTest(template="storm_combat_test", timeoutTicks=40)
    public static void drillChecksDeepShaftEnvelopeAndFirstCollision(GameTestHelper helper) {
        var level = helper.getLevel();
        var block = helper.absolutePos(new BlockPos(3, 0, 3)).atY(221);
        var point = Vec3.atCenterOf(block);
        var mouth = point.add(0, 65, 0);
        var top = point.add(0, 72, 0);
        var stop = point.add(0, 40, 0);
        level.getChunkAt(block);
        level.getChunkAt(block.offset(-3,0,-3));
        level.getChunkAt(block.offset(3,0,3));
        level.getChunkAt(block.offset(-3,0,3));
        level.getChunkAt(block.offset(3,0,-3));
        level.setBlockAndUpdate(block, Blocks.STONE_SLAB.defaultBlockState());
        var drill = new StormRingDrill(1, block, mouth, 5, () -> true, block::equals, ignored -> {});
        Vec3 target = drill.target(level);
        helper.assertTrue(target != null && target.y < point.y, "The beam must aim inside the slab shape");
        helper.assertTrue(drill.clear(level, top, stop) && drill.visible(level, stop, target),
                "A clear, centered deep shaft should accept a long beam");
        helper.assertFalse(drill.clear(level, top.add(3,0,0), stop.add(3,0,0)),
                "Envelope extended through the declared shaft wall");
        var obstruction = block.offset(2, 54, 0);
        level.setBlockAndUpdate(obstruction, Blocks.COBBLESTONE.defaultBlockState());
        helper.assertFalse(drill.clear(level, top, stop), "A block clear of the centerline still hit the revolving crew");
        level.removeBlock(obstruction, false);
        helper.assertTrue(drill.clear(level, top, stop), "A removed obstruction must allow a retry");
        var occluder = block.above(20);
        level.setBlockAndUpdate(occluder, Blocks.COBBLESTONE.defaultBlockState());
        helper.assertFalse(drill.visible(level, stop, target), "The beam skipped a nearer collision");
        level.removeBlock(occluder, false);
        helper.assertTrue(drill.visible(level, stop, target), "The same target must be available after clearing its ray");
        var unloaded = block.offset(512, 0, 512);
        helper.assertFalse(drill.clear(level, top, Vec3.atCenterOf(unloaded.above(90))),
                "An unloaded route was accepted");
        helper.succeed();
    }

    @GameTest(template="storm_combat_test", timeoutTicks=120)
    public static void concurrentPowerFiveBlastProfile(GameTestHelper helper) {
        var level = helper.getLevel();
        var base = helper.absolutePos(new BlockPos(2, 150, 2));
        var centers = new BlockPos[64];
        for (int i=0;i<centers.length;i++) {
            centers[i]=base.offset((i&7)*10,0,(i>>>3)*10);
            var p=centers[i];
            level.getChunk((p.getX()-6)>>4,(p.getZ()-6)>>4);
            level.getChunk((p.getX()+6)>>4,(p.getZ()+6)>>4);
        }
        double[][] samples=new double[4][16];
        for (int batch=0;batch<80;batch++) {
            int iteration=batch,count=batch<40?16:64;
            boolean optimized=(batch&1)==1;
            helper.runAtTickTime(2+batch,()->{
                for(int i=0;i<count;i++) {
                    var center=centers[i];
                    for(int x=0;x<2;x++)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++)
                        level.setBlock(center.offset(x,y,z),Blocks.WHITE_WOOL.defaultBlockState(),2);
                }
                long start=System.nanoTime();
                int removed=0;
                for(int i=0;i<count;i++){
                    var point=Vec3.atCenterOf(centers[i]).add(-.5,0,0);
                    if(optimized)removed+=StormBlast.explode(level,point).size();
                    else level.explode(null,point.x,point.y,point.z,5,false,net.minecraft.world.level.Level.ExplosionInteraction.MOB);
                }
                double millis=(System.nanoTime()-start)/1e6;
                helper.assertTrue(!optimized||removed>=count,"A concurrent blast failed to execute");
                int sample=(iteration%40)/2-4;
                if(sample>=0)samples[(count==16?0:2)+(optimized?1:0)][sample]=millis;
                if(iteration==79){
                    for(int row=0;row<samples.length;row++){
                        Arrays.sort(samples[row]);
                        System.out.printf(java.util.Locale.ROOT,"Storm blast %s (%d): p50 %.3f ms, p95 %.3f ms%n",
                                (row&1)==1?"optimized":"vanilla",row<2?16:64,samples[row][7],samples[row][15]);
                    }
                    helper.succeed();
                }
            });
        }
    }
}
