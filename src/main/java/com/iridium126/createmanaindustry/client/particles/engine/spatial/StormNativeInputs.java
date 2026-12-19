package com.iridium126.createmanaindustry.client.particles.engine.spatial;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionRuntime;
import com.iridium126.createmanaindustry.client.allaystorm.StormTerrainEdits;
import com.iridium126.createmanaindustry.client.allaystorm.StormMovingTerrain;
import com.iridium126.createmanaindustry.client.allaystorm.ColumnSnapshotClient;
import com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers;
import com.iridium126.createmanaindustry.content.allaystorm.DomeTemplate;
import com.iridium126.createmanaindustry.content.allaystorm.HelixGatherFrame;
import com.iridium126.createmanaindustry.content.allaystorm.HelixGatherRecovery;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket;
import com.iridium126.createmanaindustry.content.allaystorm.StarfallColumns;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets;
import com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionfc;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;

/** Accepted client events, held independently of the render thread's native work slots. */
public final class StormNativeInputs {
    private final StormControlJournal journal=new StormControlJournal();
    private com.iridium126.createmanaindustry.client.allaystorm.StormCollisionCache.Cursor terrainCursor;
    private final ArrayList<StormControlJournal.Command> pending=new ArrayList<>();
    public record RecoveryDamage(long sequence,int member,float damage,float kbX,float kbZ,float light,boolean died) {}
    private final java.util.ArrayDeque<RecoveryDamage> recoveryDamage=new java.util.ArrayDeque<>();
    private final ClientboundStormWavePacket[] helixPackets=new ClientboundStormWavePacket[STORM_DOME_SLOTS];
    private final HelixGatherRecovery[] helixRecovery=new HelixGatherRecovery[STORM_DOME_SLOTS];
    private final int[] outerCycles=new int[131072];
    private record GeodeRoster(int id,List<StormGeodePackets.Seat> seats) {}
    private final GeodeRoster[] geodes=new GeodeRoster[STORM_GEODE_SLOTS];
    private final Int2ObjectOpenHashMap<StormGeodePackets.Seat> previousSeats=new Int2ObjectOpenHashMap<>();
    private final ArrayList<StormControlJournal.Command> geodeStates=new ArrayList<>(STORM_GEODE_SLOTS);
    private final ArrayList<StormControlJournal.Command> geodePoses=new ArrayList<>(STORM_GEODE_SLOTS);
    private final ArrayList<StormControlJournal.Command> geodeMotion=new ArrayList<>(STORM_GEODE_SLOTS);
    private final ArrayDeque<StormControlJournal.Command> geodeReleases=new ArrayDeque<>();
    private final ArrayDeque<StormControlJournal.Command> geodeSeats=new ArrayDeque<>();
    private final ArrayDeque<StormControlJournal.Command> geodeFirstKnots=new ArrayDeque<>();
    private final ArrayDeque<StormControlJournal.Command> geodeLastKnots=new ArrayDeque<>();
    private int geodeCount;
    private int outerCount;
    private long generation=1, terrainVersion=Long.MIN_VALUE, projectedSequence;
    private long lastPositionSnapshot=Long.MIN_VALUE;
    private Object terrainSource, previousTarget;
    private StormTerrainEdits.Snapshot lastEdits;
    private StormMovingTerrain.Snapshot lastMoving;
    private Vec3 previousAim;
    private boolean active, needsDome;
    private String failure="";

    StormControlJournal journal(){return journal;}
    /** Client tick phase in the native input timeline, independent of server world-time corrections and GPU receipts. */
    public double displayTick(float partialTick){return journal.nextLogicalTick()-1+(double)Math.clamp(partialTick,0,1);}
    private record MotionReceipt(long sequence,
            com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion motion) {}
    private final java.util.ArrayDeque<MotionReceipt> interactionMotions = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<PendingQuery> queries = new java.util.ArrayDeque<>();
    private record PendingQuery(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request request,
                                long received) {}

    boolean request(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request request) {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        if (!active || !failure.isEmpty() || level == null) return false;
        if (queries.size() == 4) queries.removeFirst();
        queries.addLast(new PendingQuery(request, level.getGameTime()));
        return true;
    }

    private StormNativeQuery nextQuery(long tick) {
        while (!queries.isEmpty()) {
            var work = queries.removeFirst();
            if (tick - work.received() > 6 || !work.request().storm().equals(
                    com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.identity())) continue;
            long revision = interactionMotions.isEmpty() ? committedMotionRevision
                    : interactionMotions.getLast().motion().revision();
            return new StormNativeQuery(work.request(), revision);
        }
        return null;
    }

    private long committedMotionRevision;

    long committedMotionRevision() { return committedMotionRevision; }

    public void interactionStatus(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Status status) {
        if (!active) return;
        var traits = status.traits();
        add(new StormControlJournal.Command(STORM_CONTROL_MEMBER_TRAITS, status.member(), 1, 0, 0,
                new StormControlJournal.Float4(traits.scale(), traits.weight(), traits.speed(), traits.lift()),
                StormControlJournal.Float4.ZERO));
    }

    public void interactionMotion(com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion motion) {
        if (!active) return;
        var sample = motion.sample();
        int flags = switch (motion.presence()) {
            case com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion.REMOVE -> 2;
            case com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion.RESTORE -> 5;
            case com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion.IMPULSE -> 3;
            default -> motion.teleport() ? 1 : 0;
        };
        add(new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, sample.member(), 1,
                flags, 0, point(sample.position(), 0), vector(sample.velocity(), 0)));
        interactionMotions.addLast(new MotionReceipt(journal.nextSequence(), motion));
    }

    public void recoverMotions(java.util.function.Consumer<com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Motion> sink) {
        while (!interactionMotions.isEmpty()) sink.accept(interactionMotions.removeFirst().motion());
    }

    long generation(){return generation;}
    String failure(){return failure;}
    void displayCommitted(long identity,long sequence){
        if(identity!=generation)return;
        projectedSequence=Math.max(projectedSequence,sequence);
        while (!interactionMotions.isEmpty() && interactionMotions.getFirst().sequence() <= projectedSequence)
            committedMotionRevision = interactionMotions.removeFirst().motion().revision();
        while(!recoveryDamage.isEmpty()&&recoveryDamage.getFirst().sequence()<=projectedSequence)
            recoveryDamage.removeFirst();
    }
    public void stop(String reason){if(failure.isEmpty())failure=reason;journal.stop();}
    public void lifecycle(boolean active){
        generation=Math.incrementExact(generation);
        this.active=active;
        terrainCursor=null; lastMoving=null; lastEdits=null;
        projectedSequence=0;
        recoveryDamage.clear();
        interactionMotions.clear();
        queries.clear();
        committedMotionRevision = 0;
        lastPositionSnapshot=Long.MIN_VALUE;
        needsDome=false;
        invalidateTargetEdge();
        Arrays.fill(helixPackets,null);
        Arrays.fill(helixRecovery,null);
        Arrays.fill(outerCycles,0);
        outerCount=0;
        Arrays.fill(geodes,null);
        geodeCount=0;
        geodeStates.clear();
        geodePoses.clear();
        geodeMotion.clear();
        geodeReleases.clear();
        geodeSeats.clear();
        geodeFirstKnots.clear();
        geodeLastKnots.clear();
        add(StormControlJournal.Command.lifecycle(active));
    }
    public void invalidateTargetEdge(){previousTarget=null;previousAim=null;}
    private void add(StormControlJournal.Command command){pending.add(command.inGeneration(generation));}
    private void stampFrom(int first){
        for(int i=first;i<pending.size();i++)pending.set(i,pending.get(i).inGeneration(generation));
    }
    public boolean spawn(int first,int count,boolean growth){
        if(!active)return false;
        add(StormControlJournal.Command.spawn(first,count,growth));
        return true;
    }
    public void ritualOrigin(int member, Vec3 origin) {
        add(new StormControlJournal.Command(STORM_CONTROL_INTERACTION_MOTION, member, 1, 1, 0,
                point(origin, 0), StormControlJournal.Float4.ZERO));
    }
    public void damage(int member,float damage,float kbX,float kbZ,float light,boolean died){
        if(active){
            add(StormControlJournal.Command.damage(member,damage,kbX,kbZ,light,died));
            recoveryDamage.addLast(new RecoveryDamage(journal.nextSequence(),member,damage,kbX,kbZ,light,died));
        }
    }
    public void recoverDamage(java.util.function.Consumer<RecoveryDamage> sink){
        while(!recoveryDamage.isEmpty())sink.accept(recoveryDamage.removeFirst());
    }
    public void correction(int member,float x,float y,float z,float arrival,float vx,float vy,float vz,float strength){
        if(active)add(StormControlJournal.Command.correction(member,
                new StormControlJournal.Float4(x,y,z,arrival),new StormControlJournal.Float4(vx,vy,vz,strength)));
    }
    public boolean hasOuter(){return outerCount!=0;}
    public void ring(ClientboundStormRingPacket.Frame frame,long sampleTick){
        if(!active)return;
        long scope=Integer.toUnsignedLong(frame.id())|((long)frame.slot()<<32);
        var zero=vector(Vec3.ZERO,0);
        if(frame.phase()==StormRingGeometry.END){
            add(new StormControlJournal.Command(STORM_CONTROL_RING_STATE,0,1,0,scope,zero,zero));
            return;
        }
        add(new StormControlJournal.Command(STORM_CONTROL_RING_STATE,0,1,frame.phase(),scope,
                point(frame.center(),StarfallColumns.clock(sampleTick)),vector(frame.axis(),StarfallColumns.clock(frame.startTick()))));
        add(new StormControlJournal.Command(STORM_CONTROL_RING_BASIS,0,1,0,scope,
                vector(frame.right(),0),vector(frame.velocity(),0)));
        for(int rank=0;rank<frame.roster().length;rank++)
            add(new StormControlJournal.Command(STORM_CONTROL_RING_ASSIGN,frame.roster()[rank],1,rank,scope,zero,zero));
    }
    private static StormControlJournal.Float4 point(Vec3 value,float w){
        return vector(ParticleSpace.storm().local(value),w);
    }
    private static StormControlJournal.Float4 vector(Vec3 value,float w){
        return new StormControlJournal.Float4((float)value.x,(float)value.y,(float)value.z,w);
    }
    public boolean hasGeodes(){return geodeCount!=0;}
    public void geode(int slot,StormGeodePackets.Frame frame,List<StormGeodePackets.Seat> seats,int phase,
                      Vec3 center,Vec3 anchor,java.util.Set<StormGeodePackets.Seat> initialSeats,
                      List<StormGeodePackets.Seat> entering,long now,Quaternionfc rotation,Vec3 velocity,Vec3 angularVelocity){
        if(!active)return;
        long scope=StormControlJournal.Command.geodeScope(frame.id(),slot);
        geodeStates.add(new StormControlJournal.Command(STORM_CONTROL_GEODE_STATE,0,1,phase==0?STORM_GEODE_PAUSED:phase,scope,
                point(center,frame.radius()),point(frame.entrance(),frame.shaftRadius())));
        // The natural anchor also supplies a stationary transform during GATHER.
        if(phase>=STORM_GEODE_GATHER){
            geodePoses.add(new StormControlJournal.Command(STORM_CONTROL_GEODE_POSE,0,1,0,scope,
                    point(anchor,ParticleSpace.storm().localY(frame.entrance().y)),
                    new StormControlJournal.Float4(rotation.x(),rotation.y(),rotation.z(),rotation.w())));
            geodeMotion.add(new StormControlJournal.Command(STORM_CONTROL_GEODE_MOTION,0,1,0,scope,vector(velocity,frame.revision()),
                    vector(angularVelocity,0)));
        }
        // Same rigid entry as OpenGL. Coalesce any commands still waiting for
        // journal capacity, without rebuilding the whole roster each tick.
        for(var seat:entering) {
            if(!geodeSeats.isEmpty()) geodeSeats.removeIf(c->c.scope()==scope && c.member()==seat.member());
            geodeSeats.addLast(new StormControlJournal.Command(STORM_CONTROL_GEODE_SEAT,seat.member(),1,
                    seat.sector()|(seat.state()<<4)|64,scope,
                    vector(seat.entry().position(seat.local(),now),seat.lane()),
                    new StormControlJournal.Float4(seat.generation(),0,0,0)));
        }
        var previous=geodes[slot];
        if(previous==null)geodeCount++;
        else if(previous.id()==frame.id()&&previous.seats()==seats)return;
        if(previous!=null&&previous.id()==frame.id())
            for(var seat:previous.seats()) previousSeats.put(seat.member(),seat);
        var retained = new java.util.BitSet();
        var changed = new java.util.BitSet();
        for (var seat : seats) {
            retained.set(seat.member());
            if (!seat.equals(previousSeats.get(seat.member()))) changed.set(seat.member());
        }
        for (int member : previousSeats.keySet()) if (!retained.get(member)) {
            changed.set(member);
            geodeReleases.addLast(StormControlJournal.Command.geodeSeat(scope,member,STORM_GEODE_RELEASE,
                    StormControlJournal.Float4.ZERO,0));
        }
        geodeSeats.removeIf(command->command.scope()==scope&&changed.get(command.member()));
        geodeFirstKnots.removeIf(command->command.scope()==scope&&changed.get(command.member()));
        geodeLastKnots.removeIf(command->command.scope()==scope&&changed.get(command.member()));
        boolean bootstrap = previous == null || previous.id() != frame.id();
        for(var seat:seats){
            var old=previousSeats.get(seat.member());
            if(seat.equals(old))continue;
            int flags=seat.sector()|(seat.state()<<4)|(seat.entry()!=null || bootstrap && initialSeats.contains(seat) ? 64 : 0);
            geodeSeats.addLast(new StormControlJournal.Command(STORM_CONTROL_GEODE_SEAT,seat.member(),1,flags,scope,
                    vector(seat.entry()==null ? seat.local() : seat.entry().position(seat.local(),now),seat.lane()),new StormControlJournal.Float4(seat.generation(),seat.route().size(),0,0)));
            for(int start=0;start<seat.route().size();start+=8){
                float[] knots=new float[8];
                for(int i=0;i<8&&start+i<seat.route().size();i++)knots[i]=Float.intBitsToFloat(seat.route().get(start+i));
                var queue=start==0?geodeFirstKnots:geodeLastKnots;
                queue.addLast(new StormControlJournal.Command(STORM_CONTROL_GEODE_SEAT,seat.member(),1,128+start/8,scope,
                        new StormControlJournal.Float4(knots[0],knots[1],knots[2],knots[3]),
                        new StormControlJournal.Float4(knots[4],knots[5],knots[6],knots[7])));
            }
        }
        previousSeats.clear();
        geodes[slot]=new GeodeRoster(frame.id(),seats);
    }
    public void clearGeode(int slot){
        var previous=geodes[slot];
        if(previous==null)return;
        geodes[slot]=null;
        geodeCount--;
        geodeStates.add(new StormControlJournal.Command(STORM_CONTROL_GEODE_STATE,0,1,0,
                StormControlJournal.Command.geodeScope(previous.id(),slot),StormControlJournal.Float4.ZERO,
                StormControlJournal.Float4.ZERO));
    }
    private int geodeLimit;
    private void appendGeodes(int population){
        for(var command:geodeStates)add(command);
        for(var command:geodePoses)add(command);
        boolean complete = geodeReleases.size()+geodeSeats.size()+geodeFirstKnots.size()+geodeLastKnots.size()
                +pending.size()+geodeMotion.size()<=geodeLimit;
        for(var command:geodeMotion){
            if(complete)add(command);
            else add(new StormControlJournal.Command(command.operation(),command.member(),command.span(),command.flags(),
                    command.scope(),new StormControlJournal.Float4(command.a().x(),command.a().y(),command.a().z(),0),command.b()));
        }
        geodeStates.clear();
        geodePoses.clear();
        geodeMotion.clear();
        appendGeodeCommands(geodeReleases,population);
        if(!geodeReleases.isEmpty())return;
        appendGeodeCommands(geodeSeats,population);
        if(!geodeSeats.isEmpty())return;
        appendGeodeCommands(geodeFirstKnots,population);
        if(!geodeFirstKnots.isEmpty())return;
        appendGeodeCommands(geodeLastKnots,population);
    }
    private void appendGeodeCommands(ArrayDeque<StormControlJournal.Command> queue,int population){
        while(!queue.isEmpty()&&pending.size()<geodeLimit){
            var command=queue.getFirst();
            var roster=geodes[(int)(command.scope()>>>32)];
            if(roster==null||roster.id()!=(int)command.scope()){
                queue.removeFirst();
                continue;
            }
            if(command.member()>=population)break; // The population update may arrive after its assignment.
            add(queue.removeFirst());
        }
    }
    boolean outerExpected(int member,int cycle){
        return member>=0&&member<outerCycles.length&&outerCycles[member]==cycle;
    }
    public void outer(StormOuterPacket packet){
        if(!active||packet.operation()==StormOuterPacket.ARRIVED)return;
        for(int i=0;i<packet.members().length;i++){
            int member=packet.members()[i], cycle=packet.cycles()[i];
            if(packet.operation()==StormOuterPacket.START){
                if(outerCycles[member]==cycle)continue;
                if(outerCycles[member]==0)outerCount++;
                outerCycles[member]=cycle;
                double[] xyz=packet.targets();
                add(StormControlJournal.Command.outer(member,cycle,new StormControlJournal.Float4(
                        ParticleSpace.storm().localX(xyz[i*3]),ParticleSpace.storm().localY(xyz[i*3+1]),ParticleSpace.storm().localZ(xyz[i*3+2]),0)));
            }else if(outerExpected(member,cycle)){
                outerCycles[member]=0;
                outerCount--;
                add(StormControlJournal.Command.outer(member,cycle,null));
            }
        }
    }
    public void attack(int slot,ClientboundStormWavePacket packet,boolean replacement,
                       ClientboundStormColumnPacket column,float localSeconds){
        if(!active)return;
        if(packet.column()){
            if(column==null)throw new IllegalArgumentException("Column command requires its accepted packet");
            int columnSlot=slot-STORM_DOME_SLOTS;
            add(StormControlJournal.Command.columnState(columnSlot,column,replacement));
            if(replacement&&!packet.abort())for(int rank=0;rank<packet.members().length;rank++)
                add(StormControlJournal.Command.columnAssign(packet.waveId(),columnSlot,packet.members()[rank],rank));
            return;
        }
        if(packet.dome()){
            if(packet.abort()){add(StormControlJournal.Command.domeCancel(packet.waveId(),slot));return;}
            needsDome=true;
            var center=new StormControlJournal.Float4(ParticleSpace.storm().localX(packet.centerX()),ParticleSpace.storm().localY(packet.centerY()),ParticleSpace.storm().localZ(packet.centerZ()),packet.orientation());
            add(StormControlJournal.Command.domeState(packet.waveId(),slot,packet.locked()?2:1,replacement,center,
                    packet.startSec(),elapsed(packet.lockSec(),packet),elapsed(packet.diveUntilSec(),packet),packet.crownRadius()));
            for(int flow=0;flow<STORM_DOME_FLOWS;flow++){
                float pause=packet.gatherFlows().pausedAt(flow);
                if(pause>=0)add(StormControlJournal.Command.domePause(packet.waveId(),slot,flow,pause));
            }
            if(replacement)for(int rank=0;rank<packet.members().length;rank++)
                add(StormControlJournal.Command.domeAssign(packet.waveId(),slot,packet.members()[rank],rank));
        }else if(packet.helixAttack()){
            if(packet.abort()){
                add(StormControlJournal.Command.helixCancel(packet.waveId(),slot));
                helixPackets[slot]=null;helixRecovery[slot]=null;
                return;
            }
            var frames=packet.gatherFrames();
            var flight=packet.helix();
            add(StormControlJournal.Command.helixState(packet.waveId(),slot,packet.locked()?2:1,replacement,frames.length,
                    packet.startSec(),elapsed(flight.thrust(),packet),elapsed(packet.diveUntilSec(),packet),
                    Math.max(0,elapsed(packet.centerSec(),packet)),flight.speed(),flight.maxSpeed(),flight.targetArc(),true));
            int first=pending.size();
            StormControlJournal.Command.helixFrames(pending,packet.waveId(),slot,frames);
            var old=helixPackets[slot];
            var recovery=helixRecovery[slot];
            if(replacement||packet.locked()||old==null||old.gatherFrames().length==0||frames.length==0)recovery=null;
            else{
                float seconds=Math.max(0,elapsed(localSeconds,packet)-.25f);
                var previous=old.gatherFrames()[old.gatherFrames().length-1];
                if(frames[frames.length-1].version()!=previous.version()&&seconds>previous.seconds()+.251f){
                    var before=sample(old.gatherFrames(),seconds);
                    if(recovery!=null)before=recovery.apply(before,seconds);
                    recovery=HelixGatherRecovery.between(seconds,before,sample(frames,seconds));
                }
            }
            if(recovery!=helixRecovery[slot]||replacement)
                StormControlJournal.Command.helixRecovery(pending,packet.waveId(),slot,recovery);
            stampFrom(first);
            helixPackets[slot]=packet;helixRecovery[slot]=recovery;
            if(replacement)for(int rank=0;rank<packet.members().length;rank++)
                add(StormControlJournal.Command.helixAssign(packet.waveId(),slot,packet.members()[rank],rank));
        }
    }
    private static float elapsed(float time,ClientboundStormWavePacket packet){return StormAttackMembers.elapsed(time,packet.startSec());}
    private static HelixGatherFrame.Sample sample(HelixGatherFrame[] frames,float seconds){
        var selected=frames[0];
        for(var frame:frames){if(frame.seconds()>seconds)break;selected=frame;}
        return selected.sample(seconds);
    }
    public void release(int slot,ClientboundStormWavePacket packet,BitSet ranks){
        if(!active)return;
        for(int rank=ranks.nextSetBit(0);rank>=0&&rank<packet.members().length;rank=ranks.nextSetBit(rank+1)){
            int member=packet.members()[rank];
            if(packet.column())add(StormControlJournal.Command.columnRelease(packet.waveId(),slot-STORM_DOME_SLOTS,member));
            else if(packet.dome()||packet.helixAttack())add(StormControlJournal.Command.domeRelease(packet.waveId(),slot,member));
        }
    }
    public void restore(int slot,ClientboundStormWavePacket attack,StormColumnSnapshotPacket snapshot){
        if(!active)return;
        int first=pending.size();
        StormControlJournal.Command.columnRestore(pending,attack.waveId(),slot-STORM_DOME_SLOTS,snapshot.token(),
                elapsed(snapshot.sampleSec(),attack),snapshot.snapshot());
        stampFrom(first);
    }

    boolean hasPendingWork(){return !pending.isEmpty()||journal.retained()>0;}
    public boolean due(){return failure.isEmpty()&&(active||!pending.isEmpty());}
    public void capture(long gameTime,int population,int seed,Vec3 center,float radius,float rotation,float conveyor,
                        float conveyorRate,float omega,float seconds,float speed,Object target,int targetId,Vec3 aim,
                        List<? extends Player> players,double correctionHz){
        if(!due())return;
        long tick=journal.nextLogicalTick();
        var terrain=terrainRevision();
        var level=net.minecraft.client.Minecraft.getInstance().level;
        var p=active?new StormControlJournal.Parameters(generation,true,population,seed,ParticleSpace.storm().localX(center.x),ParticleSpace.storm().localY(center.y),
                ParticleSpace.storm().localZ(center.z),Math.max(2,radius),rotation,conveyor,conveyorRate,omega,seconds,speed,needsDome&&DomeTemplate.keysReady(),
                StormCollisionRuntime.minStaticSection(level)-(ParticleSpace.storm().y()>>4),StormCollisionRuntime.maxStaticSection(level)-(ParticleSpace.storm().y()>>4),
                com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.positionGeneration(),nextQuery(gameTime)):
                StormControlJournal.Parameters.inactive(generation,seconds);
        var contact=StormControlJournal.Target.ABSENT;
        if(active&&target!=null&&targetId>0&&aim!=null){
            var previous=previousTarget==target?previousAim:aim;
            contact=new StormControlJournal.Target(targetId,ParticleSpace.storm().localX(previous.x),ParticleSpace.storm().localY(previous.y),ParticleSpace.storm().localZ(previous.z),
                    ParticleSpace.storm().localX(aim.x),ParticleSpace.storm().localY(aim.y),ParticleSpace.storm().localZ(aim.z));
        }
        var samples=new ArrayList<StormControlJournal.Float4>(active?players.size():0);
        if(active)for(var player:players){
            if(player.isAlive()&&!player.isSpectator())
                samples.add(new StormControlJournal.Float4(ParticleSpace.storm().localX(player.getX()),
                        ParticleSpace.storm().localY(player.getBoundingBox().getCenter().y),ParticleSpace.storm().localZ(player.getZ()),ParticleSpace.storm().localY(player.getY())));
        }
        boolean positionSnapshot=population>0&&!samples.isEmpty()&&correctionHz>0
                &&(lastPositionSnapshot==Long.MIN_VALUE||tick-lastPositionSnapshot>=20.0/correctionHz);
        StormControlJournal.Geometry geometry=null; // Built from the same page delta on the native worker.
        var captures=active?ColumnSnapshotClient.INSTANCE.reserveNativeCaptures():List.<ColumnSnapshotClient.NativeCapture>of();
        boolean featherImpacts=active&&com.iridium126.createmanaindustry.client.particles.engine.AllayFeatherGpu.INSTANCE.needsPlayers();
        var edits=active?StormCollisionRuntime.terrainEdits():StormTerrainEdits.EMPTY;
        var moving=active?StormCollisionRuntime.movingTerrain():StormMovingTerrain.EMPTY;
        if (active) {
            var partitions = com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCollision.stormBounds(
                    net.minecraft.client.Minecraft.getInstance().level);
            var shafts = com.iridium126.createmanaindustry.client.allaystorm.StormGeodeClient.INSTANCE.shafts();
            geodeLimit = STORM_MAX_CONTROLS - shafts.size() - partitions.size();
            appendGeodes(population);
            // Read-only shaft descriptors precede the partition tail. No per-member commands.
            for (var shaft : shafts)
                pending.add(new StormControlJournal.Command(STORM_CONTROL_SHAFT_RETURN, 0, 1, 0, 0,
                        point(shaft.entrance(), shaft.shaftRadius()),
                        new StormControlJournal.Float4(ParticleSpace.storm().localY(shaft.center().y), 0, 0, 0)));
            for (var bounds : partitions) pending.add(new StormControlJournal.Command(STORM_CONTROL_PARTITION, 0, 1, 0, 0,
                    new StormControlJournal.Float4(bounds.minX()-ParticleSpace.storm().x(), bounds.minY()-ParticleSpace.storm().y(), bounds.minZ()-ParticleSpace.storm().z(), 0),
                    new StormControlJournal.Float4(ParticleSpace.storm().localX(bounds.high(0)), ParticleSpace.storm().localY(bounds.high(1)), ParticleSpace.storm().localZ(bounds.high(2)), 0)));
        }
        journal.appendWorldSample(gameTime,p,pending,terrain,contact,projectedSequence,samples,positionSnapshot,geometry,captures,
                featherImpacts,edits==lastEdits?null:edits,moving.active(),moving.changesFrom(lastMoving));
        if(moving.active())lastMoving=moving;
        lastEdits=edits;
        if(positionSnapshot)lastPositionSnapshot=tick;
        pending.clear();
        previousTarget=aim==null?null:target;previousAim=aim;
    }
    private StormControlTerrain terrainRevision(){
        var cache=StormCollisionRuntime.spatialCache();
        if(terrainSource==cache&&cache==null&&terrainVersion==0)return null;
        if(terrainSource!=cache||terrainCursor==null){
            terrainSource=cache;
            terrainCursor=cache==null?null:cache.cursor();
            if(cache==null){terrainVersion=0;return StormControlTerrain.capture(java.util.Map.of());}
        }
        var changes=terrainCursor.poll();
        return changes==null?null:StormControlTerrain.capture(changes);
    }
}
