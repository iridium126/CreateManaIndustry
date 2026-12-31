package com.iridium126.createmanaindustry.content.allaystorm;

import java.lang.reflect.*;
import java.util.*;
import com.mojang.authlib.GameProfile;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.*;

/** Exercises the real private launch/advance chain without adding test-only production APIs. */
@GameTestHolder("createmanaindustry") @PrefixGameTestTemplate(false)
public final class StormMajorAttackGameTests {
    private static final List<String> DOME_TERRAINS = List.of("Air", "Sparse", "Slope", "Dense", "Wall");
    private static final int TERRAIN_VARIANTS = 8;
    private static Object field(Object object,String name){try{var f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
    private static void set(Object object,String name,Object value){try{var f=object.getClass().getDeclaredField(name);f.setAccessible(true);f.set(object,value);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
    private static Object call(String name,Object... args){try{for(var type:List.of(AllayStormManager.class, StormAttackScheduler.class))for(var method:type.getDeclaredMethods())if(method.getName().equals(name)&&method.getParameterCount()==args.length){method.setAccessible(true);return method.invoke(null,args);}throw new NoSuchMethodException(name);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}}
    private record Scene(Object wave,FakePlayer player,AllayStormData data,Object runtime){}
    private static void gatheredAttack(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket packet,
            net.neoforged.neoforge.network.handling.IPayloadContext context){
        AllayStormManager.gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(
                packet.dimension(),packet.epoch(),packet.id(),packet.ready(),packet.eligible(),packet.flows(),packet.referenceVersion(),
                packet.sampleSec(),context.player().level().getGameTime(),packet.completed()),context);
    }
    private static float feedbackTime(Object wave,GameTestHelper helper,float elapsed){
        int duration=DomeGatherRules.durationTicks((float)field(wave,"start"),(float)field(wave,"assemble"));float now=(helper.getLevel().getGameTime()&((1<<21)-1))/20f,delta=now-(float)field(wave,"start")-DomeGatherRules.elapsedTicks(elapsed,0)/20f;
        for(String name:new String[]{"start","assemble","lock","end"})set(wave,name,(float)field(wave,name)+delta);
        set(wave,"assemble",(float)field(wave,"start")+duration/20f);
        return now;
    }
    private static Scene launch(GameTestHelper h,int kind,int members){
        return launch(h,kind,members,null);
    }
    @SuppressWarnings("unchecked")
    private static Scene launch(GameTestHelper h,int kind,int members,com.google.gson.JsonObject evidence){
        return launch(h,kind,members,evidence,false);
    }
    @SuppressWarnings("unchecked")
    private static Scene launch(GameTestHelper h,int kind,int members,com.google.gson.JsonObject evidence,boolean gatheringOnly){
        var level=h.getLevel();var ground=h.absolutePos(new BlockPos(2,30,2));level.setBlockAndUpdate(ground,Blocks.STONE.defaultBlockState());level.setBlockAndUpdate(ground.offset(4,4,0),Blocks.STONE.defaultBlockState());
        var player=new FakePlayer(level,new GameProfile(UUID.randomUUID(),"StormMajor"));player.setGameMode(GameType.SURVIVAL);player.setPos(Vec3.atBottomCenterOf(ground.above()));
        var data=new AllayStormData();data.active=true;data.count=members;data.stormSeed=123;data.createdAtGameTime=level.getGameTime();level.setData(com.iridium126.createmanaindustry.CMIAttachments.STORM_DATA.get(),data);
        Object runtime=call("runtime",level);((List<?>)field(runtime,"waves")).clear();((StormAttackDraw)field(runtime,"draw")).reset();((StormMemberRegistry)field(runtime,"members")).clear();
        var tracks=(Map<UUID,Object>)field(runtime,"tracks");tracks.clear();
        var value = new StormRuntime.Track();
        value.active = true;
        value.authority = true;
        tracks.put(player.getUUID(), value);
        set(runtime,"chaseX",player.getX()-12);set(runtime,"chaseZ",player.getZ()-12);
        if(evidence!=null&&kind==StormAttack.DOME){player.setPos(player.getX(),ServerConfig.stormChaseY-40-player.getBbHeight()/2.,player.getZ());set(runtime,"chaseX",player.getX());set(runtime,"chaseZ",player.getZ());}
        long begin=System.nanoTime();
        call("tryMajor",level,runtime,data,List.of(player),kind==StormAttack.HELIX?StormAttackKind.HELIX:StormAttackKind.DOME);
        com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.info("Storm planner kind={} members={} wallMicros={}",kind,members,(System.nanoTime()-begin)/1000);
        var waves=(List<?>)field(runtime,"waves");
        if(members<16384){h.assertTrue(waves.isEmpty(),"Original member thresholds were removed");return null;}
        h.assertTrue(waves.size()==1,"Eligible forced major attack did not START: "+AllayStormManager.attackStatus(level));Object wave=waves.getFirst();
        h.assertTrue((int)field(wave,"kind")==kind,"Wrong major attack selected");
        var start=(ClientboundStormWavePacket)call("wavePacket",wave,StormAttack.EVENT_START,true,player.getId());
        h.assertTrue(start.event()==0&&start.members().length>0,"START omitted roster");
        if(evidence!=null&&kind==StormAttack.DOME)h.assertTrue(DomeGatherRules.durationTicks(start.startSec(),start.assembleSec())==627,"Lifecycle replay did not use the GPU scene's production deadline");
        if(kind==StormAttack.HELIX){
            h.assertTrue(Math.abs(start.diveUntilSec()-start.helix().finish()-1)<.001,"Initial Helix deadline is not tail plus one second");
            call("advanceHelix",level,runtime,wave,player,level.getGameTime()+5,start.startSec()+.25f);
            h.assertTrue(Math.abs((float)field(wave,"end")-((AllayHelix.Flight)field(wave,"helix")).finish()-1)<.001,"Aiming update changed Helix deadline margin");
        }
        if(gatheringOnly)return new Scene(wave,player,data,runtime);

        float lock=(float)field(wave,kind==StormAttack.HELIX?"assemble":"lock");
        var identity=StormIdentity.of(level,data);var eligibleMask=new BitSet();eligibleMask.set(0,start.members().length);var readyMask=new BitSet();readyMask.set(0,(start.members().length*95+99)/100-1);readyMask.set(start.members().length-1);
        if(evidence!=null){var gson=new com.google.gson.Gson();readyMask=BitSet.valueOf(gson.fromJson(evidence.get("ready"),long[].class));eligibleMask=BitSet.valueOf(gson.fromJson(evidence.get("eligible"),long[].class));lock=start.startSec()+evidence.get("gatherSeconds").getAsFloat();}
        if(kind==StormAttack.DOME)lock=feedbackTime(wave,h,evidence==null?((DomeGatherRules.durationTicks(start.startSec(),start.assembleSec())+1)/2)/20f:evidence.get("gatherSeconds").getAsFloat());
        int referenceVersion=0;float referenceSeconds=0;
        if(kind==StormAttack.HELIX){lock=feedbackTime(wave,h,1f);var frames=(java.util.ArrayDeque<HelixGatherFrame>)field(wave,"helixFrames");var frame=frames.getLast();referenceVersion=frame.version();referenceSeconds=frame.seconds()+.25f;}
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?player:null);
        if(evidence==null){int required=StormGatherRules.required(start.members().length,StormGatherRules.elapsedTicks(lock,(float)field(wave,"start")),StormGatherRules.durationTicks((float)field(wave,"start"),(float)field(wave,"assemble")));readyMask.clear();readyMask.set(0,required-1);readyMask.set(start.members().length-1);}
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),start.waveId(),readyMask.toLongArray(),eligibleMask.toLongArray(),DomeGatherState.EMPTY,referenceVersion,referenceSeconds),context);
        h.assertTrue((boolean)field(wave,"gathered"),"GPU feedback did not pass real handler");
        var finished=(BitSet)field(wave,"completed");h.assertTrue(finished.cardinality()==start.members().length-readyMask.cardinality(),"Unready participants were not released");
        for(int rank=finished.nextSetBit(0);rank>=0;rank=finished.nextSetBit(rank+1))h.assertTrue(!((StormMemberRegistry)field(runtime,"members")).get(start.members()[rank]),"Unready member remained reserved");
        call(kind==StormAttack.HELIX?"advanceHelix":"advanceDome",level,runtime,wave,player,level.getGameTime()+10000,lock);
        h.assertTrue((boolean)field(wave,"locked"),"Major attack never LOCKed on rough ground");
        if(kind==StormAttack.HELIX){
            var flight=(AllayHelix.Flight)field(wave,"helix");h.assertTrue(flight.thrust()==lock,"Helix waited after assembling");
            h.assertTrue(flight.template()==start.helix().template(),"Helix changed template during gather or LOCK");
            h.assertTrue(flight.speed()==12&&flight.maxSpeed()==32,"Helix LOCK lost fixed axial or rotating speed budget");
            h.assertTrue(Math.abs((float)field(wave,"end")-flight.finish()-1)<.001,"LOCK changed Helix deadline margin");
            double x=flight.controls()[9]-flight.controls()[3],y=flight.controls()[10]-flight.controls()[4],z=flight.controls()[11]-flight.controls()[5];
            h.assertTrue(start.members().length==4096&&start.groupEnds()[0]==2048,"Helix fixed roster missing");
            h.assertTrue(Math.abs(Math.hypot((float)field(wave,"offsetX"),(float)field(wave,"offsetZ"))-(AllayStormData.vortexRadius(data.count)))<.001,"Helix not anchored outside storm");
            h.assertTrue((int)field(wave,"currentPhase")==4,"Immediate thrust missing");
        }else{
            call("advanceDome",level,runtime,wave,player,level.getGameTime()+10001,lock+.1f);
            h.assertTrue((int)field(wave,"currentPhase")==4,"Dome never began closing");
        }
        return new Scene(wave,player,data,runtime);
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void forcedDomeStartsAndClosesOnRoughGround(GameTestHelper h){launch(h,StormAttack.DOME,16384);h.succeed();}
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeBodyOverlapIsRejectedBeforeSelectionAndReservation(GameTestHelper helper){
        var scene=launch(helper,StormAttack.DOME,65536,null,true);var runtime=scene.runtime();var player=scene.player();var waves=(List<?>)field(runtime,"waves");var reserved=(StormMemberRegistry)field(runtime,"members");waves.clear();reserved.clear();set(runtime,"chaseX",0.);set(runtime,"chaseZ",0.);player.setPos(0,ServerConfig.stormChaseY-16-player.getBbHeight()/2.,0);
        int counter=(int)field(runtime,"waveIdCounter");var track=((Map<?,?>)field(runtime,"tracks")).get(player.getUUID());int[] roster=java.util.stream.IntStream.range(0,12288).toArray();helper.assertTrue(!(boolean)call("launchDome",helper.getLevel(),runtime,scene.data(),player,helper.getLevel().getGameTime(),37,roster,track),"Direct Dome launch bypassed overlap rejection");
        call("tryMajor",helper.getLevel(),runtime,scene.data(),List.of(player),StormAttackKind.DOME);helper.assertTrue(waves.isEmpty()&&reserved.mask().isEmpty()&&(int)field(runtime,"waveIdCounter")==counter,"Overlapping Dome consumed a slot, attack ID, or reservation");helper.assertTrue(((StormAttackStats)field(runtime,"stats")).get(StormAttackStats.Reason.BODY_OVERLAP)>0,"Overlap rejection was not diagnosable");player.setPos(0,ServerConfig.stormChaseY-64-player.getBbHeight()/2.,0);call("tryMajor",helper.getLevel(),runtime,scene.data(),List.of(player),StormAttackKind.DOME);helper.assertTrue(waves.size()==1&&reserved.mask().cardinality()==12288,"Clear Dome gathering volume was rejected");helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domePrestartPauseCannotLaunchOrExtendItsBudget(GameTestHelper helper){
        var scene=launch(helper,StormAttack.DOME,16384,null,true);var wave=scene.wave();float deadline=(float)field(wave,"assemble");var identity=StormIdentity.of(helper.getLevel(),scene.data());var times=new float[66];Arrays.fill(times,-1);times[0]=0;var flows=new DomeGatherState(times);var ready=new BitSet();ready.set(0,12288);
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),(int)field(wave,"id"),ready.toLongArray(),ready.toLongArray(),flows),context);helper.assertTrue(((DomeGatherState)field(wave,"gatherFlows")).revision()==flows.revision()&&!(boolean)field(wave,"gathered")&&(float)field(wave,"assemble")==deadline,"Prestart pause was lost, launched, or extended the budget");helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeDynamicGateIncludesDeadlineAndReleasesUnreadyExactlyOnce(GameTestHelper helper){
        var scene=launch(helper,StormAttack.DOME,16384,null,true);var wave=scene.wave();
        int members=((int[])field(wave,"members")).length;
        int duration=StormGatherRules.durationTicks((float)field(wave,"start"),(float)field(wave,"assemble"));
        float now=feedbackTime(wave,helper,duration/20f);
        var identity=StormIdentity.of(helper.getLevel(),scene.data());int id=(int)field(wave,"id");
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        var eligible=new BitSet();eligible.set(0,members);var ready=new BitSet();
        int required=StormGatherRules.required(members,duration,duration);ready.set(0,required-1);
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,ready.toLongArray(),eligible.toLongArray()),context);
        helper.assertTrue(!(boolean)field(wave,"gathered"),"One below the deadline threshold passed");
        ready.set(required-1);
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,ready.toLongArray(),eligible.toLongArray()),context);
        helper.assertTrue((boolean)field(wave,"gathered"),"Deadline threshold was rejected");
        helper.assertTrue((boolean)call("advanceDome",helper.getLevel(),scene.runtime(),wave,scene.player(),helper.getLevel().getGameTime(),now),"Qualified Dome cancelled");
        helper.assertTrue((boolean)field(wave,"locked")&&((BitSet)field(wave,"completed")).cardinality()==members-required,"Deadline release did not preserve ready roster");
        helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeGatherRetirementIsAuthoritativeAndIdempotent(GameTestHelper helper){
        var scene=launch(helper,StormAttack.DOME,16384,null,true);var wave=scene.wave();var runtime=scene.runtime();int[] members=(int[])field(wave,"members");
        var identity=StormIdentity.of(helper.getLevel(),scene.data());var ranks=new BitSet();ranks.set(0);ranks.set(12287);
        var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch(),(int)field(wave,"id"),ranks.toLongArray());
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        var tracks=(Map<?,?>)field(runtime,"tracks");var track=tracks.get(scene.player().getUUID());var reserved=(StormMemberRegistry)field(runtime,"members");
        set(track,"authority",false);AllayStormManager.completeAttack(packet,context);helper.assertTrue(reserved.get(members[0]),"Non-authority retired a gathering member");set(track,"authority",true);
        AllayStormManager.completeAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch()-1,packet.id(),packet.ranks()),context);helper.assertTrue(reserved.get(members[0]),"Old epoch retired a gathering member");
        AllayStormManager.completeAttack(packet,context);helper.assertTrue(!reserved.get(members[0])&&!reserved.get(members[12287])&&!((BitSet)field(wave,"membership")).get(members[0]),"Gather retirement retained membership or reservation");
        var snapshot=(ClientboundStormWavePacket)call("wavePacket",wave,0,true,scene.player().getId());helper.assertTrue(BitSet.valueOf(snapshot.completedRanks()).equals(ranks),"Observer or authority handoff revived a retired rank");
        reserved.hold(members[0]);AllayStormManager.completeAttack(packet,context);helper.assertTrue(reserved.get(members[0]),"Duplicate gather completion released a replacement owner");feedbackTime(wave,helper,0);
        var remaining=new BitSet();remaining.set(0,members.length);remaining.andNot(ranks);gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),packet.id(),remaining.toLongArray(),remaining.toLongArray()),context);
        helper.assertTrue((boolean)field(wave,"gathered")&&reserved.get(members[0]),"Readiness changed a replacement owner's reservation");
        float deadline=(helper.getLevel().getGameTime()&((1<<21)-1))/20f;call("advanceDome",helper.getLevel(),runtime,wave,scene.player(),helper.getLevel().getGameTime(),deadline);
        helper.assertTrue((boolean)field(wave,"locked")&&reserved.get(members[0])&&((BitSet)field(wave,"completed")).equals(ranks),"Scheduled release resurrected a retired rank or released its new owner");helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeAllGatherMembersRetiredReclaimsSlot(GameTestHelper helper){
        var scene=launch(helper,StormAttack.DOME,16384,null,true);int[] members=(int[])field(scene.wave(),"members");var ranks=new BitSet();ranks.set(0,members.length);var identity=StormIdentity.of(helper.getLevel(),scene.data());
        var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch(),(int)field(scene.wave(),"id"),ranks.toLongArray());
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        AllayStormManager.completeAttack(packet,context);call("tickWaves",helper.getLevel(),scene.runtime(),scene.data());var reserved=(StormMemberRegistry)field(scene.runtime(),"members");
        helper.assertTrue(((List<?>)field(scene.runtime(),"waves")).isEmpty()&&reserved.mask().isEmpty(),"All-retired gathering Dome retained a slot");reserved.hold(members[0]);AllayStormManager.completeAttack(packet,context);helper.assertTrue(reserved.get(members[0]),"Late gather completion released a replacement");helper.succeed();
    }
    private static Scene terrainScene(GameTestHelper helper,int population,int variant,float height){
        var scene=launch(helper,StormAttack.DOME,population,null,true);var runtime=scene.runtime();var player=scene.player();
        ((List<?>)field(runtime,"waves")).clear();((StormMemberRegistry)field(runtime,"members")).clear();scene.data().stormSeed=123+variant*977;
        player.setPos(0,ServerConfig.stormChaseY-height-player.getBbHeight()/2.,0);set(runtime,"chaseX",0.);set(runtime,"chaseZ",0.);
        int seed=37+variant*7919;int[] roster=AllayDome.select(population,new BitSet(),new BitSet(),12288,seed);
        var track=((Map<?,?>)field(runtime,"tracks")).get(player.getUUID());
        boolean launched=(boolean)call("launchDome",helper.getLevel(),runtime,scene.data(),player,helper.getLevel().getGameTime(),seed,roster,track);
        helper.assertTrue(launched!= (boolean)call("domeOverlapsBody",runtime,scene.data(),player),"Terrain launch did not match the overlap guard");
        return new Scene(launched?((List<?>)field(runtime,"waves")).getFirst():null,player,scene.data(),runtime);
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void exportProductionDomeTerrainPlans(GameTestHelper helper)throws Exception{
        String destination=System.getProperty("cmi.dome.domeTerrainPlans");if(destination==null){helper.succeed();return;}
        var plans=new com.google.gson.JsonArray();var gson=new com.google.gson.Gson();int[] populations={16384,65536,131072};
        for(String terrain:DOME_TERRAINS)for(int variant=0;variant<TERRAIN_VARIANTS;variant++){
            float height=terrain.equals("Air")?new float[]{0,16,40,64,96,128,-16,8}[variant]:40;int population=populations[variant%3];var scene=terrainScene(helper,population,variant,height);var entry=new com.google.gson.JsonObject();entry.addProperty("terrain",terrain);entry.addProperty("height",height);entry.addProperty("variant",variant);entry.addProperty("population",population);entry.addProperty("stormSeed",scene.data().stormSeed);entry.addProperty("bodyPhase",variant*.731);
            helper.assertTrue((scene.wave()==null)==(terrain.equals("Air")&&(variant==0||variant==1||variant==7)),"Unexpected overlap decision for the production matrix");entry.addProperty("overlapBlocked",scene.wave()==null);if(scene.wave()!=null)entry.add("packet",gson.toJsonTree(call("wavePacket",scene.wave(),0,true,scene.player().getId())));plans.add(entry);
        }
        var path=java.nio.file.Path.of(destination);java.nio.file.Files.createDirectories(path.getParent());java.nio.file.Files.writeString(path,gson.toJson(plans));helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void replayActualDomeTerrainGpuFeedback(GameTestHelper helper)throws Exception{
        String source=System.getProperty("cmi.dome.domeTerrainEvidence");if(source==null){helper.succeed();return;}
        var evidence=com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(java.nio.file.Path.of(source))).getAsJsonArray();
        helper.assertTrue(!evidence.isEmpty(),"Terrain replay requires production GPU evidence");
        var variantsByTerrain=new HashMap<String,BitSet>();
        for(var value:evidence){
            var entry=value.getAsJsonObject();
            helper.assertTrue(entry.has("production")&&entry.get("production").getAsBoolean(),
                    "Missing production marker or diagnostic body bypass in terrain evidence");
            String terrain=entry.get("terrain").getAsString();
            int variant=entry.get("variant").getAsInt();
            helper.assertTrue(DOME_TERRAINS.contains(terrain)&&variant>=0&&variant<TERRAIN_VARIANTS,
                    "Unknown production terrain plan: "+terrain+"-"+variant);
            var variants=variantsByTerrain.computeIfAbsent(terrain,ignored->new BitSet(TERRAIN_VARIANTS));
            helper.assertTrue(!variants.get(variant),"Duplicate production terrain plan: "+terrain+"-"+variant);
            variants.set(variant);
        }
        for(var terrain:variantsByTerrain.entrySet())
            helper.assertTrue(terrain.getValue().cardinality()==TERRAIN_VARIANTS,"Missing terrain plan variants: "+terrain.getKey());
        var gson=new com.google.gson.Gson();
        for(var value:evidence){
            var entry=value.getAsJsonObject();
            var scene=terrainScene(helper,entry.get("population").getAsInt(),entry.get("variant").getAsInt(),entry.get("height").getAsFloat());
            if(entry.has("overlapBlocked")&&entry.get("overlapBlocked").getAsBoolean()){helper.assertTrue(scene.wave()==null&&((StormMemberRegistry)field(scene.runtime(),"members")).mask().isEmpty(),"Overlapping Dome acquired a slot or members");continue;}helper.assertTrue(scene.wave()!=null,"Nonoverlapping production plan failed to start");var wave=scene.wave();var runtime=scene.runtime();var identity=StormIdentity.of(helper.getLevel(),scene.data());int id=(int)field(wave,"id");
            var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
            var completed=gson.fromJson(entry.get("completed"),long[].class);AllayStormManager.completeAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch(),id,completed),context);
            var snapshot=(ClientboundStormWavePacket)call("wavePacket",wave,0,true,scene.player().getId());helper.assertTrue(BitSet.valueOf(snapshot.completedRanks()).equals(BitSet.valueOf(completed)),"Terrain retirement was lost during observer recovery");
            float deadline=(float)field(wave,"assemble"),start=(float)field(wave,"start");helper.assertTrue(Math.abs(deadline-start-entry.get("deadline").getAsFloat())<.001,"GPU used a nonproduction deadline");
            float feedbackNow=feedbackTime(wave,helper,entry.get("seconds").getAsFloat());
            if(entry.get("locked").getAsBoolean()){
                float seconds=entry.get("seconds").getAsFloat();helper.assertTrue(start+seconds<deadline,"GPU readiness arrived after the real deadline");
                var flows=new DomeGatherState(gson.fromJson(entry.get("flows"),float[].class));gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,gson.fromJson(entry.get("ready"),long[].class),gson.fromJson(entry.get("eligible"),long[].class),flows),context);
                helper.assertTrue((boolean)field(wave,"gathered"),"Actual terrain masks failed the server's dynamic gate");call("advanceDome",helper.getLevel(),runtime,wave,scene.player(),helper.getLevel().getGameTime(),feedbackNow);helper.assertTrue((boolean)field(wave,"locked"),"Production terrain plan failed to LOCK");
            }else{
                gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,gson.fromJson(entry.get("ready"),long[].class),gson.fromJson(entry.get("eligible"),long[].class),new DomeGatherState(gson.fromJson(entry.get("flows"),float[].class))),context);
                helper.assertTrue(!(boolean)field(wave,"gathered"),"Incomplete terrain feedback passed the dynamic gate");helper.assertTrue(!(boolean)call("advanceDome",helper.getLevel(),runtime,wave,scene.player(),helper.getLevel().getGameTime(),(float)field(wave,"assemble")+.05f)&&!(boolean)field(wave,"locked"),"Dome released without readiness");
            }
        }helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void helixAssemblesRelativeToStormThenImmediatelyAttacks(GameTestHelper h){launch(h,StormAttack.HELIX,16384);h.succeed();}
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void spearLeadsClimbingPlayerAndExtendsFrozenPlane(GameTestHelper h){
        var scene=launch(h,StormAttack.HELIX,16384,null,true);
        var rt=(StormRuntime)scene.runtime();
        var player=scene.player();
        var data=scene.data();
        var track=rt.tracks.get(player.getUUID());
        rt.waves.clear();
        rt.members.clear();
        long tick=h.getLevel().getGameTime();
        rt.chaseX=player.getX()-AllayStormData.vortexRadius(data.count)-54;
        rt.chaseZ=player.getZ();
        rt.chaseVX=rt.chaseVZ=0;
        player.setPos(player.getX(),ServerConfig.stormChaseY-8-player.getBbHeight()/2.,player.getZ());
        player.setOnGround(false);
        for(int i=-10;i<=0;i++)track.helixAim.observe(tick+i,player.getX(),player.getY()+.72*i,player.getZ()+.96*i);
        int seed=0;
        while(track.helixAim.motion(tick).template(seed,true)!=HelixTemplate.SPEAR)seed++;
        var roster=AllayHelix.select(data.count,data.dead,rt.members.mask(),4096,data.stormSeed,seed);
        h.assertTrue((boolean)call("launchHelix",h.getLevel(),rt,data,player,tick,seed,roster,track),"Spear failed to START");
        var wave=rt.waves.getFirst();
        var reference=wave.helixFrames.getFirst().sample(.25);
        h.assertTrue(wave.helix.template()==HelixTemplate.SPEAR&&reference.axis().y>.2&&reference.axis().z>.3,"Missing 3D lead at START");
        for(int i=1;i<=5;i++){
            player.setPos(player.getX(),player.getY()+.72,player.getZ()+.96);
            track.helixAim.observe(tick+i,player.getX(),player.getY(),player.getZ());
        }
        wave.gathered=true;
        wave.lockedReference=reference;
        wave.referenceSample=.25f;
        wave.referenceVersion=1;
        call("advanceHelix",h.getLevel(),rt,wave,player,tick+5,wave.start+.25f);
        var present=player.getBoundingBox().getCenter().subtract(reference.center()).dot(reference.axis());
        h.assertTrue(wave.locked&&wave.helix.template()==HelixTemplate.SPEAR&&wave.helix.targetArc()>present+12,"Spear stopped at the old plane");
        h.assertTrue(AllayHelix.axis(wave.helix).distanceTo(reference.axis())<1e-5,"LOCK changed the accepted gather axis");
        h.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void helixDeadlineRetiresSlotAndDoesNotReleaseReplacement(GameTestHelper helper){
        var scene=launch(helper,StormAttack.HELIX,16384);var waves=(List<?>)field(scene.runtime(),"waves");var reserved=(StormMemberRegistry)field(scene.runtime(),"members");
        float now=(helper.getLevel().getGameTime()&((1<<21)-1))/20f;
        set(scene.wave(),"end",now+.05f);call("tickWaves",helper.getLevel(),scene.runtime(),scene.data());helper.assertTrue(waves.size()==1,"Helix retired before deadline");
        set(scene.wave(),"end",now-.05f);call("tickWaves",helper.getLevel(),scene.runtime(),scene.data());helper.assertTrue(waves.isEmpty()&&reserved.mask().isEmpty(),"Helix deadline retained slot or reservations");
        int member=((int[])field(scene.wave(),"members"))[0];reserved.hold(member);call("tickWaves",helper.getLevel(),scene.runtime(),scene.data());helper.assertTrue(reserved.get(member),"Repeated deadline tick released new owner");helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void helixAllCompletedRetiresBeforeDeadline(GameTestHelper helper){
        var scene=launch(helper,StormAttack.HELIX,16384);var members=(int[])field(scene.wave(),"members");var completed=new BitSet();completed.set(0,members.length);var identity=StormIdentity.of(helper.getLevel(),scene.data());
        var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch(),(int)field(scene.wave(),"id"),completed.toLongArray());
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        AllayStormManager.completeAttack(packet,context);call("tickWaves",helper.getLevel(),scene.runtime(),scene.data());
        var reserved=(StormMemberRegistry)field(scene.runtime(),"members");helper.assertTrue(((List<?>)field(scene.runtime(),"waves")).isEmpty()&&reserved.mask().isEmpty(),"All-completed Helix waited for whole-wave deadline");
        reserved.hold(members[0]);AllayStormManager.completeAttack(packet,context);helper.assertTrue(reserved.get(members[0]),"Late full completion released new owner");helper.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void majorMemberThresholdsRemain(GameTestHelper h){launch(h,StormAttack.DOME,32);launch(h,StormAttack.HELIX,32);h.succeed();}
    @SuppressWarnings("unchecked")
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void independentMajorsCanShareOneTarget(GameTestHelper h){
        var scene=launch(h,StormAttack.HELIX,65536);var rt=scene.runtime();{
            call("tryMajor",h.getLevel(),rt,scene.data(),List.of(scene.player()),StormAttackKind.DOME);
            var waves=(List<?>)field(rt,"waves");h.assertTrue(waves.size()==2,"Independent draws suppressed a second attack on the same player");
            var seen=new BitSet();for(var w:waves){int[] members=(int[])field(w,"members");var completed=(BitSet)field(w,"completed");for(int rank=0;rank<members.length;rank++)if(!completed.get(rank)){int member=members[rank];h.assertTrue(!seen.get(member),"Active major attacks shared a reserved member");seen.set(member);}}
        }h.succeed();
    }
    @SuppressWarnings("unchecked")
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void oldCompletionCannotReleaseReassignedMember(GameTestHelper h){
        var scene=launch(h,StormAttack.HELIX,16384);var rt=scene.runtime();var wave=scene.wave();var track=((Map<UUID,Object>)field(rt,"tracks")).get(scene.player().getUUID());set(track,"authority",true);
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        var mask=new BitSet();mask.set(0);var identity=StormIdentity.of(h.getLevel(),scene.data());int id=(int)field(wave,"id"),member=((int[])field(wave,"members"))[0];var reserved=(StormMemberRegistry)field(rt,"members");
        var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch(),id,mask.toLongArray());
        AllayStormManager.completeAttack(packet,context);h.assertTrue(!reserved.get(member),"Completed member stayed reserved");reserved.hold(member);
        AllayStormManager.completeAttack(packet,context);h.assertTrue(reserved.get(member),"Duplicate old completion released a new owner");
        call("releaseWave",rt,wave);h.assertTrue(reserved.get(member),"Old wave retirement released a reassigned member");h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void unattendedColumnsReleaseTheirReservations(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var runtime=scene.runtime();var columns=(StarfallColumns)field(runtime,"columns");columns.clear();
        var reserved=(StormMemberRegistry)field(runtime,"members");reserved.clear();var sync=(StarfallSnapshotSync)field(runtime,"columnSnapshots");sync.clear();
        int[] members=new int[64];for(int rank=0;rank<64;rank++)members[rank]=rank;
        var identity=StormIdentity.of(h.getLevel(),scene.data());
        var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket(identity.dimension(),identity.epoch(),999,false,1,0,4,20,25,40,0,64,0,120,0,0,16,members);
        columns.reserve(packet,reserved);sync.created(packet.id(),List.of(scene.player().getUUID()));
        call("tickColumnSnapshots",h.getLevel(),runtime,scene.data(),List.of());
        h.assertTrue(columns.snapshots().isEmpty()&&reserved.mask().isEmpty(),"Unattended column retained members");
        h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void columnSnapshotsRejectWrongStormSourceAndExpiredToken(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var runtime=scene.runtime();((List<?>)field(runtime,"waves")).clear();
        var columns=(StarfallColumns)field(runtime,"columns");columns.clear();var reserved=(StormMemberRegistry)field(runtime,"members");reserved.clear();
        var sync=(StarfallSnapshotSync)field(runtime,"columnSnapshots");sync.clear();var identity=StormIdentity.of(h.getLevel(),scene.data());
        int[] members=new int[64];for(int rank=0;rank<64;rank++)members[rank]=rank;
        var column=new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket(identity.dimension(),identity.epoch(),999,false,1,0,4,20,25,40,0,64,0,120,0,0,16,members);columns.reserve(column,reserved);
        var observer=UUID.randomUUID();var source=scene.player().getUUID();long tick=h.getLevel().getGameTime();float seconds=StarfallColumns.clock(tick);
        var snapshot=new StarfallColumnSnapshot(new float[StarfallColumnSnapshot.FLOATS]);
        var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        for(int mode=0;mode<4;mode++){
            sync.created(column.id(),List.of(source));sync.observe(column.id(),observer);var request=sync.poll(tick,source).getFirst();
            var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket(identity.dimension(),mode==0?identity.epoch()-1:identity.epoch(),column.id(),mode==2?request.token()+1:request.token(),mode==1?UUID.randomUUID():source,tick,seconds,snapshot);
            AllayStormManager.columnSnapshot(packet,context);
            var remaining=sync.accept(column.id(),request.token(),source,tick);
            h.assertTrue(mode==3?remaining.isEmpty():remaining.equals(Set.of(observer)),"Invalid response consumed a pending snapshot or valid source was rejected");
        }
        columns.clear();sync.clear();reserved.clear();h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void helixGatherFollowsBodyAndFlightFreezes(GameTestHelper h){
        var scene=launch(h,StormAttack.HELIX,16384);var wave=scene.wave();var rt=scene.runtime();var player=scene.player();long tick=h.getLevel().getGameTime();float clock=(tick&((1<<21)-1))/20f;
        set(wave,"locked",false);set(wave,"gathered",false);set(wave,"assemble",clock+1);set(wave,"lastAimTick",tick);var before=AllayHelix.axis((AllayHelix.Flight)field(wave,"helix"));
        set(rt,"chaseX",(double)field(rt,"chaseX")+7);set(rt,"chaseZ",(double)field(rt,"chaseZ")-9);player.setPos(player.getX()+50,player.getY()+40,player.getZ()-80);
        call("advanceHelix",h.getLevel(),rt,wave,player,tick+5,clock+.25f);
        var reference=((java.util.ArrayDeque<HelixGatherFrame>)field(wave,"helixFrames")).getLast();h.assertTrue(Math.abs(reference.endpoint().x-((double)field(rt,"chaseX")+(float)field(wave,"offsetX")+(double)field(rt,"chaseVX")*.25))<.001,"Continuous gather endpoint did not follow the body");
        var axis=AllayHelix.axis((AllayHelix.Flight)field(wave,"helix"));h.assertTrue(Math.acos(Math.clamp(before.dot(axis),-1,1))<=Math.toRadians(2.01),"Gather aim exceeded 8 degrees per second");
        set(wave,"lockedReference",reference.sample(reference.seconds()+.25));set(wave,"referenceSample",reference.seconds()+.25f);set(wave,"assemble",clock+.5f);set(wave,"gathered",true);call("advanceHelix",h.getLevel(),rt,wave,player,tick+10,clock+.5f);var frozen=((AllayHelix.Flight)field(wave,"helix")).controls().clone();
        player.setPos(player.getX()-100,player.getY()+80,player.getZ()+100);call("advanceHelix",h.getLevel(),rt,wave,player,tick+15,clock+.75f);
        h.assertTrue(Arrays.equals(frozen,((AllayHelix.Flight)field(wave,"helix")).controls()),"Launched route followed a moving target");h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void deadHelixMemberDoesNotHoldReservation(GameTestHelper h){var scene=launch(h,StormAttack.HELIX,16384);int member=((int[])field(scene.wave(),"members"))[0];scene.data().dead.set(member);call("retireDeadMember",h.getLevel(),scene.runtime(),member,Vec3.ZERO);h.assertTrue(((BitSet)field(scene.wave(),"completed")).get(0),"Dead member blocked completion");h.assertTrue(!((StormMemberRegistry)field(scene.runtime(),"members")).get(member),"Dead member stayed reserved");h.succeed();}

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeDeathsRetireDuringGatherAndAfterLock(GameTestHelper h){
        for(boolean gathering:new boolean[]{true,false}){
            var scene=launch(h,StormAttack.DOME,16384);var wave=scene.wave();var runtime=scene.runtime();
            set(wave,"locked",!gathering);set(wave,"gathered",false);
            int member=((int[])field(wave,"members"))[0];scene.data().dead.set(member);
            call("retireDeadMember",h.getLevel(),runtime,member,Vec3.ZERO);
            var completed=(BitSet)field(wave,"completed");var reserved=(StormMemberRegistry)field(runtime,"members");
            h.assertTrue(completed.get(0)&&!reserved.get(member)&&!((BitSet)field(wave,"membership")).get(member),"Dome death retained rank or reservation");
            var snapshot=(ClientboundStormWavePacket)call("wavePacket",wave,0,true,scene.player().getId());
            h.assertTrue(BitSet.valueOf(snapshot.completedRanks()).get(0),"Observer snapshot revived a dead rank");
            reserved.hold(member);call("retireDeadMember",h.getLevel(),runtime,member,Vec3.ZERO);
            h.assertTrue(reserved.get(member),"Duplicate death released a reassigned member");reserved.drop(member);
            completed.set(0,((int[])field(wave,"members")).length);
            call("tickWaves",h.getLevel(),runtime,scene.data());
            h.assertTrue(((List<?>)field(runtime,"waves")).isEmpty(),"Completed Dome retained its major slot");
        }
        h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void gatherCannotReleaseAPreviouslyFinishedMembersNewOwner(GameTestHelper h){
        var scene=launch(h,StormAttack.HELIX,16384);var w=scene.wave();var rt=scene.runtime();int[] members=(int[])field(w,"members");var completed=(BitSet)field(w,"completed");int rank=completed.nextSetBit(0),member=members[rank];var reserved=(StormMemberRegistry)field(rt,"members");reserved.hold(member);
        set(w,"locked",false);set(w,"gathered",false);float now=(h.getLevel().getGameTime()&((1<<21)-1))/20f;set(w,"assemble",now+20);
        var selected=new BitSet();selected.set(0,members.length);selected.andNot(completed);var identity=StormIdentity.of(h.getLevel(),scene.data());
        var ctx=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),(int)field(w,"id"),selected.toLongArray(),selected.toLongArray(),DomeGatherState.EMPTY,((java.util.ArrayDeque<HelixGatherFrame>)field(w,"helixFrames")).getLast().version(),((java.util.ArrayDeque<HelixGatherFrame>)field(w,"helixFrames")).getLast().seconds()+.25f),ctx);
        h.assertTrue((boolean)field(w,"gathered")&&reserved.get(member),"Gather feedback released a new attack's reservation");h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeFixed12288AndFrozenCenter(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var w=scene.wave();h.assertTrue(((int[])field(w,"members")).length==12288,"Dome did not select exactly 12288");
        double x=(double)field(w,"centerX"),y=(double)field(w,"centerY"),z=(double)field(w,"centerZ");h.assertTrue(Math.abs(y-scene.player().getBoundingBox().getCenter().y)<.001,"Dome center is not player body center");
        set(w,"locked",false);set(w,"gathered",false);scene.player().setPos(x+100,y+20,z-100);call("advanceDome",h.getLevel(),scene.runtime(),w,null,h.getLevel().getGameTime()+5,(float)field(w,"start")+.3f);
        h.assertTrue((double)field(w,"centerX")==x&&(double)field(w,"centerY")==y&&(double)field(w,"centerZ")==z,"Dome followed original target");h.succeed();
    }
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void livingThreshold16383Rejected(GameTestHelper h){launch(h,StormAttack.DOME,16383);launch(h,StormAttack.HELIX,16383);h.succeed();}
    @SuppressWarnings("unchecked")
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeHighRankCompletionAndGatherTimeout(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var w=scene.wave();var rt=scene.runtime();var track=((Map<UUID,Object>)field(rt,"tracks")).get(scene.player().getUUID());set(track,"authority",true);
        var ctx=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        var identity=StormIdentity.of(h.getLevel(),scene.data());var bits=new BitSet();bits.set(12287);int id=(int)field(w,"id"),member=((int[])field(w,"members"))[12287];AllayStormManager.completeAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch(),id,bits.toLongArray()),ctx);
        h.assertTrue(!((StormMemberRegistry)field(rt,"members")).get(member),"Rank 12287 failed to release");set(w,"locked",false);set(w,"gathered",false);float deadline=(float)field(w,"assemble");boolean advanced=(boolean)call("advanceDome",h.getLevel(),rt,w,scene.player(),h.getLevel().getGameTime()+2000,deadline+.25f);h.assertTrue(!advanced&&!(boolean)field(w,"locked"),"Unqualified Dome did not cancel at timeout");h.succeed();
    }

    @SuppressWarnings("unchecked")
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void gatheredFeedbackChecksIdentityAndImmediatelyLocks(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var w=scene.wave();var rt=scene.runtime();var track=((Map<UUID,Object>)field(rt,"tracks")).get(scene.player().getUUID());set(track,"authority",true);set(w,"locked",false);set(w,"gathered",false);float now=(h.getLevel().getGameTime()&((1<<21)-1))/20f;set(w,"assemble",now+20);
        var ctx=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);var identity=StormIdentity.of(h.getLevel(),scene.data());int id=(int)field(w,"id");
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch()-1,id,new long[0],new long[0]),ctx);h.assertTrue(!(boolean)field(w,"gathered"),"Old epoch authorized launch");
        set(track,"authority",false);gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,new long[0],new long[0]),ctx);h.assertTrue(!(boolean)field(w,"gathered"),"Non-authority authorized launch");set(track,"authority",true);
        var ready=new BitSet();ready.set(0,11674);var eligible=(BitSet)ready.clone();gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,ready.toLongArray(),eligible.toLongArray()),ctx);h.assertTrue(!(boolean)field(w,"gathered"),"Unconfirmed missing members reduced the gather denominator");
        feedbackTime(w,h,0);ready.set(0,12288);eligible.set(0,12288);
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,ready.toLongArray(),eligible.toLongArray()),ctx);
        call("advanceDome",h.getLevel(),rt,w,null,h.getLevel().getGameTime()+1,now+.05f);
        h.assertTrue((boolean)field(w,"locked")&&(float)field(w,"lock")<now+20,"Qualified readiness waited for the old deadline");h.succeed();
    }
    @SuppressWarnings("unchecked")
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void dome12287AvailableSkipsBut12288Launches(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var rt=scene.runtime();var waves=(List<?>)field(rt,"waves");waves.clear();var reserved=(StormMemberRegistry)field(rt,"members");reserved.clear();for (int i=12287;i<16384;i++)reserved.hold(i);{
            call("tryMajor",h.getLevel(),rt,scene.data(),List.of(scene.player()),StormAttackKind.DOME);h.assertTrue(waves.isEmpty(),"12287 available members launched Dome");
            reserved.drop(12287);
            call("tryMajor",h.getLevel(),rt,scene.data(),List.of(scene.player()),StormAttackKind.DOME);h.assertTrue(waves.size()==1&&((int[])field(waves.getFirst(),"members")).length==12288,"12288 available members did not launch");
        }h.succeed();
    }
    @SuppressWarnings("unchecked")
    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domeHitsOtherPlayersOnceAndKeepsVanillaInvulnerability(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var player=new FakePlayer(h.getLevel(),new GameProfile(UUID.randomUUID(),"DomeVictim")){@Override public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource source){return false;}};try{var protection=net.minecraft.server.level.ServerPlayer.class.getDeclaredField("spawnInvulnerableTime");protection.setAccessible(true);protection.setInt(player,0);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}player.setGameMode(GameType.SURVIVAL);player.setPos(scene.player().position());var tracks=(Map<UUID,Object>)field(scene.runtime(),"tracks");tracks.put(player.getUUID(),tracks.get(scene.player().getUUID()));
        var ctx=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?player:null);var identity=StormIdentity.of(h.getLevel(),scene.data());int id=(int)field(scene.wave(),"id");var members=(int[])field(scene.wave(),"members");
        set(scene.wave(),"lock",StarfallColumns.clock(h.getLevel().getGameTime())-.05f);
        var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket(identity.dimension(),id,identity.epoch(),h.getLevel().getGameTime(),StarfallColumns.clock(h.getLevel().getGameTime()),(float)player.getX()+1,(float)player.getY(),(float)player.getZ());float before=player.getHealth();AllayStormManager.handleWaveContact(packet,ctx);h.assertTrue(player.getHealth()<before,"Other active player was not hit");float after=player.getHealth();AllayStormManager.handleWaveContact(packet,ctx);h.assertTrue(player.getHealth()==after,"Duplicate Dome contact damaged twice");player.invulnerableTime=0;AllayStormManager.handleWaveContact(new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket(identity.dimension(),id,identity.epoch(),packet.sampleTick(),packet.sampleSec(),packet.relX(),packet.relY(),packet.relZ()),ctx);h.assertTrue(player.getHealth()==after,"Dome bypassed vanilla invulnerability");h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=100) public static void domeTemplateCrossesStationaryCenterAndSettlesOnce(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384);var wave=scene.wave();var victim=new FakePlayer(h.getLevel(),new GameProfile(UUID.randomUUID(),"DomeCenter")){@Override public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource source){return false;}};
        try{var f=net.minecraft.server.level.ServerPlayer.class.getDeclaredField("spawnInvulnerableTime");f.setAccessible(true);f.setInt(victim,0);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
        double cx=(double)field(wave,"centerX"),cy=(double)field(wave,"centerY"),cz=(double)field(wave,"centerZ");victim.setGameMode(GameType.SURVIVAL);victim.setPos(cx,cy-.9,cz);
        @SuppressWarnings("unchecked") var tracks=(Map<UUID,Object>)field(scene.runtime(),"tracks");tracks.put(victim.getUUID(),tracks.get(scene.player().getUUID()));
        Vec3 hit=null;double best=100;float elapsed=0;
        for(double t=0;t<DomeTemplate.duration(0);t+=.025){var point=DomeTemplate.point(0,t*6).add(cx,cy-.3,cz);double distance=point.distanceTo(victim.position().add(0,.5,0));if(distance<best){best=distance;hit=point;elapsed=(float)t;}}
        h.assertTrue(best<1.6,"Reference core channel never contacts stationary center player");
        float now=StarfallColumns.clock(h.getLevel().getGameTime()),lock=(float)field(wave,"lock");
        set(wave,"lock",now-elapsed);
        set(wave,"end",now-elapsed+((float)field(wave,"end")-lock));
        var ctx=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?victim:null);
        var identity=StormIdentity.of(h.getLevel(),scene.data());int id=(int)field(wave,"id");var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket(identity.dimension(),id,identity.epoch(),h.getLevel().getGameTime(),StarfallColumns.clock(h.getLevel().getGameTime()),(float)hit.x,(float)hit.y,(float)hit.z);
        float health=victim.getHealth();AllayStormManager.handleWaveContact(packet,ctx);h.assertTrue(victim.getHealth()<health,"Stationary center candidate did not settle damage");health=victim.getHealth();AllayStormManager.handleWaveContact(packet,ctx);h.assertTrue(victim.getHealth()==health,"Center contact applied twice");h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domePartialFlowAcceptsOneLateSample(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384,null,true);var wave=scene.wave();
        long now=h.getLevel().getGameTime();
        float sample=feedbackTime(wave,h,0);
        set(wave,"start",sample-1f);set(wave,"assemble",sample-.1f);
        var identity=StormIdentity.of(h.getLevel(),scene.data());int id=(int)field(wave,"id");
        var ctx=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        var eligible=new BitSet();eligible.set(2,12288);
        var completed=new BitSet();completed.set(0,2);
        var ready=(BitSet)eligible.clone();ready.clear(12287);
        float[] times=new float[66];Arrays.fill(times,-1);times[0]=.2f;
        var flows=new DomeGatherState(times);
        AllayStormManager.gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(
                identity.dimension(),identity.epoch(),id,ready.toLongArray(),eligible.toLongArray(),flows,0,0,now,completed.toLongArray()),ctx);
        h.assertTrue(!(boolean)field(wave,"gathered")&&((BitSet)field(wave,"completed")).isEmpty(),"Dome accepted a sample produced after the deadline");
        AllayStormManager.gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(
                identity.dimension(),identity.epoch(),id,ready.toLongArray(),eligible.toLongArray(),flows,0,0,now-2,completed.toLongArray()),ctx);
        h.assertTrue((boolean)field(wave,"gathered")&&((BitSet)field(wave,"completed")).cardinality()==3,
                "Dome rejected a timely sample with two proven exits and one unready member");
        h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=40) public static void domePausedClocksSurviveSnapshotsAndLock(GameTestHelper h){
        var scene=launch(h,StormAttack.DOME,16384,null,true);var w=scene.wave();var rt=scene.runtime();float deadline=(float)field(w,"assemble");
        var ctx=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
        feedbackTime(w,h,0);deadline=(float)field(w,"assemble");
        float[] times=new float[66];Arrays.fill(times,-1);times[65]=0;var flows=new DomeGatherState(times);var identity=StormIdentity.of(h.getLevel(),scene.data());int id=(int)field(w,"id");var ready=new BitSet();ready.set(0,12288);
        gatheredAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(identity.dimension(),identity.epoch(),id,ready.toLongArray(),ready.toLongArray(),flows),ctx);
        var before=(ClientboundStormWavePacket)call("wavePacket",w,0,true,scene.player().getId());
        h.assertTrue(before.gatherFlows().revision()==1&&before.assembleSec()==deadline&&(boolean)field(w,"gathered"),"Gather report lost the flow clock or changed its budget");
        call("advanceDome",h.getLevel(),rt,w,null,h.getLevel().getGameTime(),deadline);
        var lock=(ClientboundStormWavePacket)call("wavePacket",w,2,false,-1);h.assertTrue((boolean)field(w,"locked")&&(float)field(w,"lock")==deadline,"LOCK omitted planned release time");h.succeed();
    }

    @GameTest(template="storm_combat_test",timeoutTicks=100) public static void domeProductionGpuFeedbackLocksAndDamagesOnce(GameTestHelper h){
        String path=System.getProperty("cmi.dome.evidence");
        if(path==null){com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.info("Dome GPU replay not requested; use -PdomeEvidence=build/dome-v14/gpu-evidence.json");h.succeed();return;}
        try{
            var evidence=com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(java.nio.file.Path.of(path))).getAsJsonObject();
            try(var in=DomeTemplate.class.getResourceAsStream("/data/createmanaindustry/dome-template-v4.bin")){
                var hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));h.assertTrue(hash.equals(evidence.get("sha256").getAsString()),"GPU evidence belongs to a different template");
            }
            h.assertTrue(evidence.has("production")&&evidence.get("production").getAsBoolean(),"Diagnostic contact bypass is not production GPU evidence");var scene=launch(h,StormAttack.DOME,16384,evidence);var victim=new FakePlayer(h.getLevel(),new GameProfile(UUID.randomUUID(),"GpuDomeCenter")){@Override public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource source){return false;}};victim.setGameMode(GameType.SURVIVAL);
            @SuppressWarnings("unchecked") var tracks=(Map<UUID,Object>)field(scene.runtime(),"tracks");tracks.put(victim.getUUID(),tracks.get(scene.player().getUUID()));
            var invulnerable=net.minecraft.server.level.ServerPlayer.class.getDeclaredField("spawnInvulnerableTime");invulnerable.setAccessible(true);invulnerable.setInt(victim,0);
            double x=(float)field(scene.wave(),"centerX"),y=(float)field(scene.wave(),"centerY"),z=(float)field(scene.wave(),"centerZ");victim.setPos(x,y-.9,z);
            var hit=evidence.getAsJsonArray("contact");int rank=hit.get(0).getAsInt();
            int[] members=(int[])field(scene.wave(),"members");
            h.assertTrue(rank>=0&&rank<members.length&&!((BitSet)field(scene.wave(),"completed")).get(rank),
                    "Actual GPU contact came from an unready or missing member");
            var identity=StormIdentity.of(h.getLevel(),scene.data());int id=(int)field(scene.wave(),"id");
            set(scene.wave(),"lock",StarfallColumns.clock(h.getLevel().getGameTime())-hit.get(4).getAsFloat());
            var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket(identity.dimension(),id,identity.epoch(),h.getLevel().getGameTime(),StarfallColumns.clock(h.getLevel().getGameTime()),(float)x+hit.get(1).getAsFloat(),(float)y+hit.get(2).getAsFloat(),(float)z+hit.get(3).getAsFloat());
            var context=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?victim:null);
            float health=victim.getHealth();AllayStormManager.handleWaveContact(packet,context);h.assertTrue(victim.getHealth()<health,"Production GPU center contact did not settle server damage");health=victim.getHealth();AllayStormManager.handleWaveContact(packet,context);h.assertTrue(victim.getHealth()==health,"Production GPU contact settled twice");
            if(evidence.has("injectedBoundaryMember")&&evidence.get("injectedBoundaryMember").getAsInt()>=0){
                int boundaryRank=evidence.get("injectedBoundaryMember").getAsInt(),boundaryMember=members[boundaryRank];var completed=new BitSet();completed.set(boundaryRank);
                var authority=(net.neoforged.neoforge.network.handling.IPayloadContext)Proxy.newProxyInstance(StormMajorAttackGameTests.class.getClassLoader(),new Class[]{net.neoforged.neoforge.network.handling.IPayloadContext.class},(proxy,method,args)->method.getName().equals("player")?scene.player():null);
                var completion=new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(identity.dimension(),identity.epoch(),id,completed.toLongArray());AllayStormManager.completeAttack(completion,authority);
                var reserved=(StormMemberRegistry)field(scene.runtime(),"members");h.assertTrue(((BitSet)field(scene.wave(),"completed")).get(boundaryRank)&&!reserved.get(boundaryMember)&&!((BitSet)field(scene.wave(),"membership")).get(boundaryMember),"GPU boundary completion did not release server ownership");
                victim.invulnerableTime=0;float after=victim.getHealth();AllayStormManager.handleWaveContact(new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket(identity.dimension(),id,identity.epoch(),packet.sampleTick(),packet.sampleSec(),packet.relX(),packet.relY(),packet.relZ()),context);h.assertTrue(victim.getHealth()==after,"Duplicate batch contact settled damage");
                reserved.hold(boundaryMember);AllayStormManager.completeAttack(completion,authority);h.assertTrue(reserved.get(boundaryMember),"Duplicate boundary completion released a new owner");
                com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.info("Dome GPU boundary rank={} released; late contact and duplicate completion rejected",boundaryRank);
            }
            h.succeed();
        }catch(Exception failure){throw new IllegalStateException("Dome GPU evidence replay failed",failure);}
    }

}
