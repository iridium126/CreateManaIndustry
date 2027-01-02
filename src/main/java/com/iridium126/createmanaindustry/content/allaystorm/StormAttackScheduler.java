package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormWaveUpdate;
import java.util.BitSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import com.iridium126.createmanaindustry.content.allaystorm.StormRuntime.Track;
import static com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager.MAX_WAVES;

final class StormAttackScheduler {
    static final int DOME_RECEIPT_GRACE = 4;

    private StormAttackScheduler() {}

    static void tick(ServerLevel level, StormRuntime rt, AllayStormData data, Vec3 stormCenter,
                     Set<UUID> activeObservers) {
        var frame = rt.observers;
        tickWaves(level, rt, data);
        long now = level.getGameTime();
        var nearby = rt.nearby().draw(data, stormCenter.add(rt.chaseVX * .2, 0, rt.chaseVZ * .2),
                now + 4, rt.members.mask(), rt.returns, now);
        boolean geodes = rt.structures.available();
        // Snapshot before assigning targets so a natural shot cannot also open a fallback draw.
        boolean fallback = geodes && !rt.structures.naturalBusy();
        List<ServerPlayer> sphereDue = List.of();
        int dueMask = 0;
        for (int i = 0; i < StormAttackKind.count(); i++) {
            var kind = StormAttackKind.at(i);
            if (rt.draw.anyDue(kind, frame.candidates(kind, kind == StormAttackKind.SPHERE ? fallback : geodes), ServerPlayer::getUUID, now))
                dueMask |= 1 << i;
        }

        // Rotate contested draws. Even an empty draw must advance existing attacks
        // and initialize newly eligible players' independent cooldowns.
        int first = rt.draw.start(dueMask);
        StormMemberReturns.Release release = (member, point, margin) ->
                offerOrReturn(rt, data, level.getGameTime(), member, point, margin);
        for (int i = 0; i < StormAttackKind.count(); i++) {
            var kind = StormAttackKind.at(first + i);
            var stats = switch (kind) {
                case COLUMNS -> rt.columns.stats;
                case RING -> rt.rings.stats;
                case HELIX, DOME -> rt.stats;
                case GEODE -> rt.structures.stats;
                case SPHERE -> rt.structures.spheres.stats;
            };
            var due = rt.draw.due(kind, frame.candidates(kind, kind == StormAttackKind.SPHERE ? fallback : geodes), ServerPlayer::getUUID, now,
                    level.random::nextDouble, stats);
            switch (kind) {
                case COLUMNS -> rt.columns.tick(level, data, rt.chaseX, rt.chaseZ, due,
                        rt.members, () -> nextAttackId(rt), packet -> {
                            if (!packet.abort()) rt.columnSnapshots.created(packet.id(),
                                    frame.active.stream().map(ServerPlayer::getUUID).toList());
                            for (var player : frame.active) PacketDistributor.sendToPlayer(player, packet);
                        }, release, nearby);
                case RING -> rt.rings.tick(level, data, stormCenter, frame.active, due, rt.members,
                        release, nearby, () -> nextAttackId(rt), packet -> {
                            for (var player : frame.active) PacketDistributor.sendToPlayer(player, packet);
                        });
                case HELIX, DOME -> {
                    if (!due.isEmpty()) tryMajor(level, rt, data, due, kind);
                }
                case SPHERE -> sphereDue = due;
                case GEODE -> rt.structures.tick(data, stormCenter, due, activeObservers, rt.members,
                        release, rt.rings, () -> nextAttackId(rt), packet -> StormReplication.broadcastFormation(level, packet));
            }
        }
        // Always advance gathers after natural recruitment, irrespective of the rotating draw order.
        if (geodes) rt.structures.spheres.tick(level, rt.structures, data, stormCenter, sphereDue, rt.members, release,
                () -> nextAttackId(rt), packet -> StormReplication.broadcastFormation(level, packet));
    }

    /**
     * One launched attack. Everything on it is wire state (identical on
     * every client); the only server-only field is {@code reported} — the
     * per-member contact dedupe (a member lands its shot exactly once per
     * attack). Member positions never live here: the server owns the route,
     * the clients' GPU pools hold where each member is.
     */
    static final class Wave {
        static final float START_DELAY=.2f;
        final int id,seed; final UUID target; final long epoch,launchTick;
        final int[] members; final int perColumn,columns,tier; final BitSet membership=new BitSet();
        final BitSet completed=new BitSet();
        float offsetX,offsetZ;
        final AllayDome.Contacts reported=new AllayDome.Contacts();
        int kind, fallbackReason, currentPhase=1; int[] groupEnds;
        double centerX,centerY,centerZ; float orientation,centerSec; int direction=1;
        int abortReason;
        long lastDomeGatherSample=Long.MIN_VALUE;
        AllayHelix.Flight helix; final java.util.ArrayDeque<HelixGatherFrame> helixFrames=new java.util.ArrayDeque<>(); HelixGatherFrame.Sample lockedReference; float referenceSample; int referenceVersion; AllayHelix.Selection helixRoster; long lastObstacleTick;
        final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap memberColumns=new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        final float start; final double crownX,crownY,crownZ; float assemble,radius;
        DomeGatherState gatherFlows=DomeGatherState.EMPTY;
        float lock,end; float[] route,landings; boolean locked,gathered; long lastAimTick;
        Wave(int id,int seed,UUID target,long epoch,long tick,StormAttackMembers.Selection selection,int tier,int kind,float now,double x,double y,double z,float stormRadius,float[] route){
            this.id=id;this.seed=seed;this.target=target;this.epoch=epoch;launchTick=tick;this.kind=kind;
            members=selection.members();perColumn=selection.perColumn();columns=selection.columns();this.tier=tier;
            groupEnds=AllayDome.columns(members.length,perColumn);
            memberColumns.defaultReturnValue(-1);for(int i=0;i<members.length;i++){membership.set(members[i]);memberColumns.put(members[i],i/perColumn);}start=now+START_DELAY;assemble=start;lock=start;end=start;
            crownX=x;crownY=y+8;crownZ=z;this.radius=StormAttackMembers.crownRadius(stormRadius,columns);this.route=route;
            landings=new float[columns*4];lastAimTick=tick;
        }
    }
    /** Shared-clock seconds — the SAME domain every client derives: (gameTime mod 2^21)/20. */
    static float clockSeconds(long gameTime) {
        return (gameTime & ((1 << 21) - 1)) / 20.0f;
    }

    /** Retires and advances live plans. Independent launch clocks run in tryMajor. */
    private static void tickWaves(ServerLevel level, StormRuntime rt, AllayStormData data) {
        if (rt.waves.isEmpty() && !data.active)
            return;
        long now = level.getGameTime();
        float nowSec = clockSeconds(now);

        // expire (deterministic on clients too — no packet needed) / abort (target gone)
        Iterator<Wave> it = rt.waves.iterator();
        while (it.hasNext()) {
            Wave w = it.next();
            ServerPlayer tp = level.getServer().getPlayerList().getPlayer(w.target);
            Track tt = rt.tracks.get(w.target);
            boolean invalid = tp == null || tp.serverLevel() != level
                    || tt == null || !tt.active || !tp.isAlive();
            if (w.completed.cardinality()==w.members.length || StormAttackMembers.elapsed(nowSec,w.end)>0 || now-w.launchTick>12000) {
                releaseWave(rt,w);
                var point=waveReturnPoint(level,w,true);var margin=waveReturnMargin(w,true);
                for(int rank=0;rank<w.members.length;rank++)if(!w.completed.get(rank)){
                    if(w.locked)offerOrReturn(rt,data,now,w.members[rank],point,margin);
                    else markReturn(rt,data,now,w.members[rank],point,margin);
                }
                it.remove();

            } else if ((invalid && StormAttack.requiresTarget(w.kind,w.locked)) || !data.active) {
                broadcastWave(level,rt,ClientboundStormWavePacket.abort(w.id,w.epoch,w.kind==StormAttack.HELIX?6:0));
                releaseWave(rt,w);
                var point=waveReturnPoint(level,w,false);var margin=waveReturnMargin(w,false);
                for(int rank=0;rank<w.members.length;rank++)if(!w.completed.get(rank))
                    offerOrReturn(rt,data,now,w.members[rank],point,margin);
                it.remove();

            } else if(!(w.kind==StormAttack.HELIX?advanceHelix(level,rt,w,tp,now,nowSec):w.kind==StormAttack.DOME&&advanceDome(level,rt,w,tp,now,nowSec))) {
                if(w.abortReason==7)rt.stats.count(StormAttackStats.Reason.GATHER_TIMEOUT);broadcastWave(level,rt,ClientboundStormWavePacket.abort(w.id,w.epoch,w.abortReason));releaseWave(rt,w);it.remove();
            }
        }

    }

    private static void tryMajor(ServerLevel level,StormRuntime rt,AllayStormData data,List<ServerPlayer> due,StormAttackKind kind){
        if(rt.waves.size()>=MAX_WAVES){rt.stats.count(StormAttackStats.Reason.CAPACITY);return;}
        int alive=data.aliveCount();
        if(alive<kind.minMembers()){rt.stats.count(StormAttackStats.Reason.TOO_FEW);return;}
        ServerPlayer target=null;
        for(var p:due){
            if(!kind.withinRange(p.getX(),p.getZ(),rt.chaseX,rt.chaseZ,data.count))continue;
            if(rt.waves.stream().anyMatch(w->w.kind==kind.wireKind()&&w.target.equals(p.getUUID())))continue;
            if(kind==StormAttackKind.DOME&&domeOverlapsBody(rt,data,p)){rt.stats.count(StormAttackStats.Reason.BODY_OVERLAP);continue;}
            target=p;break;
        }
        if(target==null)return;int seed=level.random.nextInt(1<<24);var track=rt.tracks.get(target.getUUID());
        if(kind==StormAttackKind.HELIX){
            var roster=AllayHelix.select(data.count,data.dead,rt.members.mask(),4096,data.stormSeed,seed);
            if(roster.members().length!=4096){rt.stats.count(StormAttackStats.Reason.RESERVED);return;}
            if(!launchHelix(level,rt,data,target,level.getGameTime(),seed,roster,track))rt.stats.count(StormAttackStats.Reason.RESOURCE);
        }else{
            int quota=AllayDome.MAX_MEMBERS;
            int[] roster=AllayDome.select(data.count,data.dead,rt.members.mask(),quota,seed);
            if(roster.length!=AllayDome.MAX_MEMBERS){rt.stats.count(StormAttackStats.Reason.RESERVED);return;}
            if(!launchDome(level,rt,data,target,level.getGameTime(),seed,roster,track))rt.stats.count(StormAttackStats.Reason.RESOURCE);
        }
    }

    static int nextAttackId(StormRuntime rt){
        int id=++rt.waveIdCounter;if(id>=1<<24)rt.waveIdCounter=id=1;return id;
    }
    static ClientboundStormWavePacket wavePacket(Wave w,int event,boolean roster,int targetId){
        return new ClientboundStormWavePacket(w.id,w.epoch,event,w.seed,targetId,w.tier,w.columns,w.perColumn,w.start,w.assemble,w.lock,w.end,w.crownX,w.crownY,w.crownZ,w.radius,roster?w.members:new int[0],w.route.clone(),w.landings.clone(),w.kind,w.currentPhase,w.groupEnds.clone(),w.centerX,w.centerY,w.centerZ,w.orientation,w.direction,w.centerSec,w.fallbackReason,w.helix,roster?w.completed.toLongArray():new long[0],w.gatherFlows,w.lockedReference!=null&&w.currentPhase>=3?new HelixGatherFrame[]{HelixGatherFrame.frozen(w.referenceVersion,w.referenceSample,w.lockedReference)}:w.helixFrames.toArray(HelixGatherFrame[]::new));
    }


    private static boolean launchHelix(ServerLevel level,StormRuntime rt,AllayStormData data,ServerPlayer target,long tick,int seed,AllayHelix.Selection roster,Track track){
        var motion=track.helixAim.motion(tick);
        int template=motion.template(seed,!target.onGround());
        if(!HelixTemplate.available(template))return false;
        double dx=target.getX()-rt.chaseX,dz=target.getZ()-rt.chaseZ,n=Math.hypot(dx,dz);
        if(n<1){double a=(seed&65535)*Math.PI*2/65536;dx=Math.cos(a);dz=Math.sin(a);n=1;}
        float offset=(float)AllayStormData.vortexRadius(data.count),ox=(float)(dx/n*offset),oz=(float)(dz/n*offset);
        Vec3 from=new Vec3(rt.chaseX,ServerConfig.stormChaseY,rt.chaseZ),center=from.add(ox,-8,oz);
        Vec3 position=target.getBoundingBox().getCenter();
        Vec3 intercept=motion.predict(center,position,template,Wave.START_DELAY+HelixGatherFrame.DELAY);
        Vec3 axis=intercept.subtract(center).normalize();
        if(axis.lengthSqr()<.5)axis=new Vec3(-dx/n,-1,-dz/n).normalize();
        double exit=HelixAim.exit(center,axis,position,intercept);
        if(!(exit<=928))return false;
        int id=nextAttackId(rt);
        Wave w=new Wave(id,seed,target.getUUID(),StormIdentity.of(level,data).epoch(),tick,new StormAttackMembers.Selection(2,2048,roster.members()),5,StormAttack.HELIX,clockSeconds(tick),from.x,from.y-8,from.z,AllayStormData.vortexRadius(data.count),new float[]{(float)from.x,(float)from.y,(float)from.z,(float)center.x,(float)center.y,(float)center.z});
        w.helixRoster=roster;w.radius=32;w.groupEnds=roster.ends();w.offsetX=ox;w.offsetZ=oz;
        w.centerX=center.x;w.centerY=center.y;w.centerZ=center.z;w.centerSec=clockSeconds(tick);
        // Account for 2m/s body motion and worst-case rotating outer-envelope velocity.
        w.assemble=w.start+AllayHelix.gatherSeconds(AllayStormData.vortexRadius(data.count));
        w.lock=w.assemble;w.helix=AllayHelix.linearFlight(roster,center,axis,exit,w.assemble,template);
        w.end=AllayHelix.deadline(w.helix);
        w.helixFrames.add(HelixGatherFrame.initial(center,axis,new Vec3(rt.chaseVX,0,rt.chaseVZ)));
        w.memberColumns.clear();for(int rank=0;rank<w.members.length;rank++)w.memberColumns.put(w.members[rank],rank/2048);
        rt.members.reserve(w.id, w.members);rt.waves.add(w);
        rt.stats.count(StormAttackStats.Reason.LAUNCHED);broadcastWave(level,rt,wavePacket(w,StormAttack.EVENT_START,true,target.getId()));return true;
    }
    private static boolean advanceHelix(ServerLevel level,StormRuntime rt,Wave w,ServerPlayer target,long tick,float clock){
        float now=w.start+StormAttackMembers.elapsed(clock,w.start);
        if(!w.locked){
            if(target==null){w.abortReason=6;return false;}
            if(StormGatherRules.elapsedTicks(clock,w.start)>StormGatherRules.durationTicks(w.start,w.assemble)&&!w.gathered){w.abortReason=7;return false;}
            if(!w.gathered&&tick-w.lastAimTick<5)return true;
            int template=w.helix.template();
            Vec3 position=target.getBoundingBox().getCenter();
            var motion=rt.tracks.get(w.target).helixAim.motion(tick);
            if(w.gathered){
                var reference=w.lockedReference;Vec3 center=reference.center(),axis=reference.axis();
                w.centerX=center.x;w.centerY=center.y;w.centerZ=center.z;w.centerSec=w.start+w.referenceSample;
                // The accepted gather basis stays frozen. Only the plane along it may move.
                double exit=HelixAim.exit(center,axis,position,motion.predict(center,position,template,0));
                if (!(exit <= 928)) { w.abortReason = 8; return false; }
                w.helix=AllayHelix.linearFlight(w.helixRoster,center,axis,exit,now,template);
                w.assemble=now;w.lock=now;w.locked=true;w.currentPhase=4;w.end=AllayHelix.deadline(w.helix);
                broadcastWave(level, rt, new StormWaveUpdate(w.id, w.epoch, w.seed, target.getId(), w.locked,
                        w.assemble, DomeGatherState.EMPTY, new StormWaveUpdate.Aim(center, axis, exit,
                        w.centerSec, HelixGatherFrame.frozen(w.referenceVersion,w.referenceSample,w.lockedReference))));
            }else{
                w.lastAimTick=tick;
                var previous=w.helixFrames.getLast();
                // Midpoint of the new segment in the client's delayed playback clock.
                double delay=previous.seconds()+1.5*HelixGatherFrame.STEP+HelixGatherFrame.DELAY-(now-w.start);
                Vec3 intercept=motion.predict(previous.endpoint(),position,template,delay);
                HelixGatherFrame frame=previous.next(intercept,new Vec3(rt.chaseVX,0,rt.chaseVZ),new Vec3(rt.chaseX+w.offsetX,ServerConfig.stormChaseY-8,rt.chaseZ+w.offsetZ));
                w.helixFrames.add(frame);while(w.helixFrames.size()>9)w.helixFrames.removeFirst();
                var reference=frame.sample(frame.seconds());Vec3 center=reference.center(),axis=reference.axis();
                w.centerX=center.x;w.centerY=center.y;w.centerZ=center.z;w.centerSec=now;
                double exit=HelixAim.exit(center,axis,position,intercept);
                if (!(exit <= 928)) { w.abortReason = 8; return false; }
                w.helix=AllayHelix.linearFlight(w.helixRoster,center,axis,exit,w.assemble,template);
                w.end=AllayHelix.deadline(w.helix);
                broadcastWave(level, rt, new StormWaveUpdate(w.id, w.epoch, w.seed, target.getId(), w.locked,
                        w.assemble, DomeGatherState.EMPTY, new StormWaveUpdate.Aim(center, axis, exit,
                        w.centerSec, frame)));
            }
        }
        w.currentPhase=w.locked?4:1;return true;
    }

    private static boolean domeOverlapsBody(StormRuntime rt,AllayStormData data,ServerPlayer target){
        double horizontal=Math.hypot((float)target.getX()-(float)rt.chaseX,(float)target.getZ()-(float)rt.chaseZ),vertical=(float)target.getBoundingBox().getCenter().y-ServerConfig.stormChaseY;
        return AllayDome.overlapsStormBody(horizontal,vertical,AllayStormData.vortexRadius(data.count));
    }
    private static boolean launchDome(ServerLevel level,StormRuntime rt,AllayStormData data,ServerPlayer target,long tick,int seed,int[] roster,Track track){
        if(domeOverlapsBody(rt,data,target))return false;
        if(!DomeTemplate.available())return false;
        double x=target.getX(),z=target.getZ(),y=target.getBoundingBox().getCenter().y;
        float now=clockSeconds(tick),radius=32,orientation=(StormAttackMembers.mix(seed)&65535)*(float)(Math.PI*2/65536);
        Vec3 from=new Vec3(rt.chaseX,ServerConfig.stormChaseY,rt.chaseZ);
        Wave w=new Wave(nextAttackId(rt),seed,target.getUUID(),StormIdentity.of(level,data).epoch(),tick,
            new StormAttackMembers.Selection(1,AllayDome.MAX_MEMBERS,roster),5,StormAttack.DOME,now,from.x,from.y-8,from.z,AllayStormData.vortexRadius(data.count),
            new float[]{(float)from.x,(float)from.y,(float)from.z,(float)x,(float)y,(float)z});
        w.radius=radius;w.groupEnds=new int[]{AllayDome.MAX_MEMBERS};w.orientation=orientation;
        w.centerX=x;w.centerY=y;w.centerZ=z;w.centerSec=now;
        w.assemble=w.start+AllayDome.gatherSeconds(from.distanceTo(new Vec3(x,y,z)),AllayStormData.vortexRadius(data.count));
        w.lock=w.assemble;w.end=w.assemble+60.25f;
        for(int rank=0;rank<roster.length;rank++)w.memberColumns.put(roster[rank],0);
        rt.members.reserve(w.id, roster);
        rt.waves.add(w);rt.stats.count(StormAttackStats.Reason.LAUNCHED);
        broadcastWave(level,rt,wavePacket(w,StormAttack.EVENT_START,true,target.getId()));return true;
    }
    private static boolean advanceDome(ServerLevel level,StormRuntime rt,Wave w,ServerPlayer target,long tick,float clock){
        float now=w.start+StormAttackMembers.elapsed(clock,w.start);
        if(!w.locked){
            if(DomeGatherRules.elapsedTicks(clock,w.start)>DomeGatherRules.durationTicks(w.start,w.assemble)+DOME_RECEIPT_GRACE&&!w.gathered){w.abortReason=7;return false;}
            if(!w.gathered)return true;
            w.assemble=now;w.lock=now;w.locked=true;w.currentPhase=4;w.end=now+60.25f;
            broadcastWave(level,rt,new StormWaveUpdate(w.id,w.epoch,w.seed,target==null?-1:target.getId(),true,w.assemble,w.gatherFlows,null));
        }
        return true;
    }
    private static void releaseWave(StormRuntime rt,Wave wave){rt.members.releaseUnfinished(wave.id, wave.members, wave.completed);}

    /** Transfers a finished member to the outer loop, or registers its return when the loop is closed. */
    static void offerOrReturn(StormRuntime rt,AllayStormData data,long now,int member,Vec3 point,double margin){
        if(data.dead.get(member) || rt.members.get(member))return;
        if(!rt.outer.offer(member,rt.members))rt.returns.released(member,now,point,margin);
    }
    static void markReturn(StormRuntime rt,AllayStormData data,long now,int member,Vec3 point,double margin){
        if(!data.dead.get(member) && !rt.members.get(member))rt.returns.released(member,now,point,margin);
    }
    /**
     * Helix finishes on the frozen plane even when the player has flown on.
     * Gather failures and aborts release at the wave anchor.
     */
    static Vec3 waveReturnPoint(ServerLevel level,Wave w,boolean finished){
        if(finished&&w.locked&&w.kind==StormAttack.HELIX&&w.lockedReference!=null)
            return w.lockedReference.center().add(w.lockedReference.axis().scale(w.helix.targetArc()));
        if(finished){
            ServerPlayer target=level.getServer().getPlayerList().getPlayer(w.target);
            if(target!=null)return target.getBoundingBox().getCenter();
        }
        return new Vec3(w.centerX,w.centerY,w.centerZ);
    }
    static double waveReturnMargin(Wave w,boolean finished){
        if(w.kind==StormAttack.HELIX)return 32;
        return finished?35:32;
    }
    /** Broadcasts a wave event to every active-track player (all must render the same attack). */
    static void broadcastWave(ServerLevel level, StormRuntime rt, net.minecraft.network.protocol.common.custom.CustomPacketPayload packet) {
        for (var entry : rt.tracks.entrySet()) {
            if (!entry.getValue().active)
                continue;
            ServerPlayer p = rt.level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (p != null && p.serverLevel() == rt.level)
                PacketDistributor.sendToPlayer(p, packet);
        }
    }
}
