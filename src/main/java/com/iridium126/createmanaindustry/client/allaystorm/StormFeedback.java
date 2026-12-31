package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;
import com.iridium126.createmanaindustry.content.allaystorm.HelixTemplate;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormPositionFrame;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormPositionsPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/** Owns independent position/wave feedback responsibility and correction input. */
public final class StormFeedback {

    /** gameTime (ticks) of the last dispatched position snapshot. */
    private long lastSnapshotGameTime = Long.MIN_VALUE;
    /** Set when the compute phase dispatched a readback; consumed at fence poll. */
    private final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap interactionMotionTicks = new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();

    private final StormCorrectionHistory history = new StormCorrectionHistory();
    private final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap hitUntil = new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();

    public void interactionMotion(int member, long tick) {
        history.invalidate(member);
        interactionMotionTicks.put(member, tick);
    }

    void advanceCorrections(long tick) { history.advance(tick, particles); }

    private long rotateUntil = Long.MIN_VALUE;
    private long lastSent = Long.MIN_VALUE;

    public boolean rotating(long tick) {
        return tick < rotateUntil;
    }

    public StormPositionFrame rotationFrame(long tick) {
        var runtime = AllayStormRuntime.INSTANCE;
        var state = runtime.feedbackState();
        if (!rotating(tick) || !state.active() || !state.authority() || state.correctionHz() <= 0
                || lastSnapshotGameTime != Long.MIN_VALUE && tick - lastSnapshotGameTime < 20.0 / state.correctionHz())
            return null;
        lastSnapshotGameTime = tick;
        return new StormPositionFrame(runtime.positionGeneration(), state.center());
    }

    private StormPositionFrame positionFrame;
    public StormPositionFrame positionFrame() { return positionFrame; }
    public void resetPositionClock() {
        rotateUntil = lastSent = Long.MIN_VALUE;
        correctionClock.reset();
        history.clear();
        lastSnapshotGameTime = Long.MIN_VALUE;
    }

    private boolean stormPosPending = false;
    private long stormPosGameTime = 0;
    private com.iridium126.createmanaindustry.content.allaystorm.StormIdentity stormPosIdentity;
    private final com.iridium126.createmanaindustry.content.allaystorm.StormStreamClock correctionClock = new com.iridium126.createmanaindustry.content.allaystorm.StormStreamClock();

    /**
     * Applies one relayed position snapshot ({@code entries} stride
     * {@code 8: memberIdx, pad, posRelToAnchor.xyz, vel.xyz}) by writing soft
     * correction slots — positions are never written directly (no teleports);
     * the update pass eases members toward the extrapolated targets.
     */
    public void applyCorrections(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormPositionsPacket packet) {
        var state=AllayStormRuntime.INSTANCE.feedbackState();
        var level = Minecraft.getInstance().level;
        if (level == null || packet.frame().generation() != AllayStormRuntime.INSTANCE.positionGeneration()
                || !correctionClock.acceptSnapshot(packet.identity(), AllayStormRuntime.INSTANCE.identity(), level.dimension().location(), packet.gameTime())) return;
        float[] entries = packet.entries();
        long gameTime = packet.gameTime();
        if (!state.active() || entries == null || entries.length < 8)
            return;
        long now = level.getGameTime();
        int cap = StormIdentityBuffers.LIMIT;
        for (int o = 0; o + 7 < entries.length; o += 8) {
            int memberIdx = (int) entries[o];
            if (memberIdx < 0 || memberIdx >= cap || gameTime <= interactionMotionTicks.getOrDefault(memberIdx, Long.MIN_VALUE))
                continue; // no correction slot exists for this identity
            double mx = (double) packet.frame().x() + entries[o + 2];
            double my = (double) packet.frame().y() + entries[o + 3];
            double mz = (double) packet.frame().z() + entries[o + 4];
            if (gameTime <= hitUntil.getOrDefault(memberIdx, Long.MIN_VALUE)) continue;
            history.accept(memberIdx, new StormCorrectionHistory.Sample(gameTime, new Vec3(mx, my, mz),
                    new Vec3(entries[o + 5], entries[o + 6], entries[o + 7])), now, state.authority(), particles);
        }
    }

    /**
     * Applies a hit correction from a server DAMAGE broadcast: every client
     * (authority included) eases the struck member to the attacker's exact
     * hit spot over a short strong window, so hurt-flash / corpse / poof all
     * play at the same place without any periodic snapshot needing to catch up.
     */
    public void applyHitCorrection(int memberIdx, Vec3 position, long gameTime) {
        var state=AllayStormRuntime.INSTANCE.feedbackState();
        if (!state.active() || memberIdx < 0 || memberIdx >= StormIdentityBuffers.LIMIT)
            return;
        float arrival = (gameTime & ((1L<<21)-1))*.05f;
        history.invalidate(memberIdx);
        hitUntil.put(memberIdx, gameTime + 5);
        particles.correction(memberIdx,
                ParticleSpace.storm().localX(position.x),
                ParticleSpace.storm().localY(position.y),
                ParticleSpace.storm().localZ(position.z),
                arrival, 0f, 0f, 0f, 10.0f);
    }

    // ---- authority position readback -------------------------------------------

    /**
     * 6c. Authority-only: dispatches {@code stormpos.comp} over the freshly
     * written pool at the configured snapshot rate, compacting storm members
     * within melee reach of any synced player into the staging buffer. The
     * readback happens at the next fence poll ({@link #acceptPositionSnapshot})
     * and ships as a {@link ServerboundStormPositionsPacket}. Skipped on
     * non-authority clients and while no storm runs; costs the distance tests
     * alone in steady state. {@code upper} is the engine's dispatch bound
     * over its pool census ({@code aliveKnown + spawnDelta + 64}) — pool
     * bookkeeping stays on the engine side of the seam.
     */
    public void dispatchStormPosReadback(int slot, int cap, int upper) {
        if(!AllayStormRuntime.INSTANCE.active())return;
        var state=AllayStormRuntime.INSTANCE.feedbackState();
        if (this.stormPosPending || !state.active() || !state.authority() || state.correctionHz() <= 0)
            return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null)
            return;
        long now = mc.level.getGameTime();
        if (rotating(now)) return;
        if (this.lastSnapshotGameTime != Long.MIN_VALUE
                && now - this.lastSnapshotGameTime < 20.0 / state.correctionHz())
            return;
        if (upper <= 0 || state.players() <= 0)
            return;
        this.lastSnapshotGameTime = now;
        if (!particles.capturePositions(slot, state.center(), state.players())) return;
        this.positionFrame = new StormPositionFrame(AllayStormRuntime.INSTANCE.positionGeneration(), state.center());
        this.stormPosPending = true;
        this.stormPosGameTime = now;
        this.stormPosIdentity = AllayStormRuntime.INSTANCE.identity();
    }

    /**
     * Consumes a pending storm position readback at the fence poll (success
     * path): reads the staging buffer and ships it to the server.
     */
    public boolean positionSnapshotPending() { return this.stormPosPending; }
    public long positionSnapshotTime() { return this.stormPosGameTime; }
    public com.iridium126.createmanaindustry.content.allaystorm.StormIdentity positionSnapshotIdentity() { return stormPosIdentity; }

    public void acceptPositionSnapshot(com.iridium126.createmanaindustry.content.allaystorm.StormIdentity identity, long gameTime, StormPositionFrame frame, float[] entries) {
        var level = Minecraft.getInstance().level;
        if (identity == null || level == null || !identity.equals(AllayStormRuntime.INSTANCE.identity())
                || !identity.dimension().equals(level.dimension().location()) || !AllayStormRuntime.INSTANCE.feedbackState().authority()) return;
        if (frame == null || frame.generation() != AllayStormRuntime.INSTANCE.positionGeneration()
                || entries == null || entries.length < 8 || gameTime <= lastSent) return;
        if (!rotating(gameTime) && entries.length == ServerboundStormPositionsPacket.MAX_ENTRIES * 8) {
            // Probe the standard backend again after a bounded interval, even if the shared readback fails.
            rotateUntil = gameTime + 41;
            lastSnapshotGameTime = gameTime;
        }
        lastSent = gameTime;
        PacketDistributor.sendToServer(new ServerboundStormPositionsPacket(identity.dimension(), identity.epoch(), gameTime, frame, entries));
    }

    /** Drops a pending readback (fence WAIT_FAILED; a fresh one is scheduled anyway). */
    public void dropPositionSnapshot() {
        this.stormPosPending = false;
    }

    /**
     * Wave-contact detection dispatch (render thread, after the stormpos
     * readback — the same freshly written pool + counter slot). Cruise uses
     * one workgroup for aggregate correction diagnostics; waves and returns
     * additionally audit members. The tiny staging buffer rides the
     * frame fence back and {@link #acceptWaveSnapshot} ships the reports.
     */
    public boolean dispatchWaveContactReadback(int slot,Vec3 aim,Vec3 previous,int target,float dt) {
        if(aim==null||!AllayStormRuntime.INSTANCE.active())return false;
        var state=AllayStormRuntime.INSTANCE.feedbackState();
        int mask=AllayStormRuntime.INSTANCE.waveFeedbackMask(previous==null?aim:previous,aim,target);
        if (!state.active() || (mask==0&&!StarfallGpuBuffers.INSTANCE.navigationReady()))
            return false;
        return particles.captureWaveContacts(slot,mask,aim,previous,state.time(),dt,StarfallGpuBuffers.INSTANCE);
    }

    /**
     * Consumes one fenced publication. The contact batch contains at most
     * one entry per attack for this client and uses world-space hit points.
     */
    private final java.util.Map<Integer,Integer> outerReported=new java.util.HashMap<>();
    public void clearOuterReports(){outerReported.clear();}
    public void outerReleased(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket packet){for(int i=0;i<packet.members().length;i++)outerReported.remove(packet.members()[i],packet.cycles()[i]);}
    public void acceptNativeOuter(java.util.List<com.iridium126.createmanaindustry.content.allaystorm.StormOuterLoop.Flight> flights){
        var runtime=AllayStormRuntime.INSTANCE;
        var identity=runtime.identity();
        if(identity==null||!runtime.feedbackState().authority())return;
        flights.removeIf(flight->!runtime.livingMember(flight.member())
                ||outerReported.getOrDefault(flight.member(),0)==flight.cycle());
        if(flights.isEmpty())return;
        PacketDistributor.sendToServer(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.batch(
                identity.dimension(),identity.epoch(),
                com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.ARRIVED,flights));
        for(var flight:flights)outerReported.put(flight.member(),flight.cycle());
    }
    private final java.util.Map<Integer,java.util.BitSet> completions=new java.util.HashMap<>();
    private final java.util.Map<AllayStormRuntime.ContactAuthority,Long> gathered=new java.util.HashMap<>();
    private final java.util.Map<AllayStormRuntime.ContactAuthority,Integer> flowRevisions=new java.util.HashMap<>();
    private long completionTick=Long.MIN_VALUE;
    public record NativeHit(int target,float x,float y,float z,float time) {}
    public void acceptNativeRegional(ParticleSpace origin,long tick,int id,long[] readyWords,long[] completed,int blocked,int unknown,
            com.iridium126.createmanaindustry.content.allaystorm.DomeGatherState flows,int reference,float referenceSeconds,
            NativeHit hit){
        var mc=Minecraft.getInstance();
        var runtime=AllayStormRuntime.INSTANCE;
        var owner=runtime.contactAuthority(id);
        var attack=runtime.wavePacket(id);
        if(mc.level==null||owner==null||attack==null||attack.column())return;
        nativeContact(origin,owner,tick,hit);
        var effective=runtime.nativeEffectiveRoster(id);
        var ready=java.util.BitSet.valueOf(readyWords);
        ready.and(effective);
        runtime.gatherProgress(id,new int[]{ready.cardinality(),effective.cardinality(),blocked,unknown});
        if(!runtime.feedbackState().authority())return;
        if(attack.locked()||!attack.dome())nativeCompletions(owner,completed);
        if(attack.locked())return;
        if(attack.dome()){
            effective.andNot(java.util.BitSet.valueOf(completed));
            ready.and(effective);
        }
        float sample=(tick&((1L<<21)-1))*.05f;
        long now=mc.level.getGameTime();
        boolean enough=(!attack.helixAttack()||reference>0)
                &&(completed.length!=0||now-gathered.getOrDefault(owner,now-5)>=5)
                &&com.iridium126.createmanaindustry.content.allaystorm.StormGatherRules.valid(
                        ready,effective,attack.members().length,sample,attack.startSec(),attack.assembleSec())
                &&(!attack.helixAttack()||attack.helix().template()!=HelixTemplate.SPEAR||HelixTemplate.conesReady(ready,effective));
        if(!enough&&(!attack.dome()||completed.length==0)&&flows.revision()<=flowRevisions.getOrDefault(owner,0))return;
        if(enough)gathered.put(owner,now);
        flowRevisions.merge(owner,flows.revision(),Math::max);
        PacketDistributor.sendToServer(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(
                mc.level.dimension().location(),owner.epoch(),owner.id(),enough?ready.toLongArray():new long[0],
                enough?effective.toLongArray():new long[0],flows,reference,referenceSeconds,tick,attack.dome()?completed:new long[0]));
    }
    public void acceptNativeColumn(ParticleSpace origin,long tick,int id,int token,long completed,long installed,Vec3 sound,NativeHit hit){
        var runtime=AllayStormRuntime.INSTANCE;
        var owner=runtime.contactAuthority(id);
        var attack=runtime.columnPacket(id);
        if(Minecraft.getInstance().level==null||owner==null||attack==null)return;
        runtime.nativeColumnSimulated(id);
        if(sound!=null)runtime.columnTouchSound(origin,id,(float)sound.x,(float)sound.y,(float)sound.z);
        for(long remaining=installed;remaining!=0;remaining&=remaining-1)
            ColumnSnapshotClient.INSTANCE.installed(id,Long.numberOfTrailingZeros(remaining),token);
        nativeContact(origin,owner,tick,hit);
        if(completed!=0&&runtime.feedbackState().authority())nativeCompletions(owner,new long[]{completed});
    }
    private void nativeCompletions(AllayStormRuntime.ContactAuthority owner,long[] ranks){
        if(ranks.length==0)return;
        var level=Minecraft.getInstance().level;
        if(level!=null)PacketDistributor.sendToServer(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(
                level.dimension().location(),owner.epoch(),owner.id(),ranks));
    }
    private void nativeContact(ParticleSpace origin,AllayStormRuntime.ContactAuthority owner,long tick,NativeHit hit){
        var mc=Minecraft.getInstance();
        if(hit==null||mc.player==null||mc.player.getId()!=hit.target()||mc.level==null
                ||!mc.player.isAlive()||mc.player.isSpectator()
                ||!AllayStormRuntime.INSTANCE.acceptsContactNow(owner.id(),hit.time())||!acceptSample(owner,tick))return;
        sendContact(origin,owner.id(),owner.epoch(),tick,hit.time(),hit.x(),hit.y(),hit.z());
    }

    // Both backends reduce contact positions in the active Storm's simulation space.
    private static void sendContact(ParticleSpace origin,int id,long epoch,long tick,float time,float x,float y,float z) {
        PacketDistributor.sendToServer(new ServerboundStormWaveContactPacket(
                Minecraft.getInstance().level.dimension().location(),id,epoch,tick,time,
                origin.x()+(double)x,origin.y()+(double)y,origin.z()+(double)z));
    }
    public void acceptWaveSnapshot(ParticleSpace origin,long tick,boolean targetCurrent,float[] entries) {
        retireWaves();
        if (entries == null)
            return;
        var domeExits=new java.util.HashMap<Integer,java.util.BitSet>();
        var flowTimes=new java.util.HashMap<Integer,float[]>();
        var flowVersions=new java.util.HashMap<Integer,Integer>();
        var ready=new java.util.HashMap<Integer,java.util.BitSet>();
        var eligible=new java.util.HashMap<Integer,java.util.BitSet>();
        var gatherSamples=new java.util.HashMap<Integer,Float>();
        var counts=new java.util.HashMap<Integer,int[]>();
        var references=new java.util.HashMap<Integer,float[]>();
        var outerArrivals=new java.util.ArrayList<com.iridium126.createmanaindustry.content.allaystorm.StormOuterLoop.Flight>();
        for(int o=0;o+5<entries.length;o+=6){int member=Math.round(entries[o]),id=Math.round(entries[o+1]);var w=AllayStormRuntime.INSTANCE.contactAuthority(id);
            if(member== -15){int cycle=Math.round(entries[o+2])|(Math.round(entries[o+3])<<16),domain=Math.round(entries[o+4])|(Math.round(entries[o+5])<<16);if(StarfallGpuBuffers.INSTANCE.outerFeedback(id,cycle,domain)&&outerReported.getOrDefault(id,0)!=cycle)outerArrivals.add(new com.iridium126.createmanaindustry.content.allaystorm.StormOuterLoop.Flight(id,cycle,0,0,0));continue;}
            if(member== -11){AllayStormRuntime.INSTANCE.navigationProgress(0,entries[o+2],entries[o+3],entries[o+4],entries[o+5]);continue;}
            if(member== -13){AllayStormRuntime.INSTANCE.depenetrationProgress(0,entries[o+2],entries[o+3],entries[o+4],entries[o+5]);continue;}
            if(member== -14){AllayStormRuntime.INSTANCE.depenetrationProgress(4,entries[o+2],entries[o+3],0,0);continue;}
            if(member== -12){AllayStormRuntime.INSTANCE.navigationProgress(4,entries[o+2],entries[o+3],0,0);continue;}
            if(member== -10){if(w!=null)references.put(id,new float[]{entries[o+2],entries[o+3]});continue;}
            if(member== -9){ColumnSnapshotClient.INSTANCE.installed(id,Math.round(entries[o+2]),Math.round(entries[o+3])|(Math.round(entries[o+4])<<16));continue;}
            if(member== -8){if(w!=null)flowVersions.put(id,Math.round(entries[o+2]));continue;}
            if(member== -7){if(w!=null){int flow=Math.round(entries[o+2]);float pause=entries[o+3];if(flow>=0&&flow<66&&Float.isFinite(pause)&&pause>=0&&pause<=600){float[] times=flowTimes.computeIfAbsent(id,k->{float[] t=new float[66];java.util.Arrays.fill(t,-1);return t;});times[flow]=pause;}}continue;}
            if(member== -6){if(w!=null){int[] c={Math.round(entries[o+2]),Math.round(entries[o+3]),Math.round(entries[o+4]),Math.round(entries[o+5])};counts.put(id,c);AllayStormRuntime.INSTANCE.gatherProgress(id,c);}continue;}
            if(member== -4||member== -5){
                float sample=entries[o+5];
                if(w!=null&&Float.isFinite(sample)){
                    gatherSamples.merge(id,sample,(first,next)->first.equals(next)?first:Float.NaN);
                    int word=Math.round(entries[o+2]),bits=Math.round(entries[o+3])|(Math.round(entries[o+4])<<16);
                    if(word>=0&&word<384){var mask=(member== -4?ready:eligible).computeIfAbsent(id,k->new java.util.BitSet());for(int bit=0;bit<32;bit++)if((bits&(1<<bit))!=0)mask.set(word*32+bit);}
                }
                continue;
            }
            if(member== -3){StormCollisionRuntime.arrived(id,Math.round(entries[o+2]));continue;}
            if(member== -2){if(w!=null){int word=Math.round(entries[o+2]),bits=Math.round(entries[o+3])|(Math.round(entries[o+4])<<16);if(word>=0&&word<384){var plan=AllayStormRuntime.INSTANCE.wavePacket(id);var sink=plan!=null&&plan.dome()&&!plan.locked()?domeExits:completions;var mask=sink.computeIfAbsent(id,k->new java.util.BitSet());for(int bit=0;bit<32;bit++)if((bits&(1<<bit))!=0)mask.set(word*32+bit);}}continue;}
            if(member<0){if(w!=null)AllayStormRuntime.INSTANCE.columnTouchSound(origin,id,entries[o+2],entries[o+3],entries[o+4]);continue;}
            if(!targetCurrent||w==null||!AllayStormRuntime.INSTANCE.acceptsContactNow(id,entries[o+5])||!acceptSample(w,tick))continue;
            sendContact(origin,id,w.epoch(),tick,entries[o+5],entries[o+2],entries[o+3],entries[o+4]);
        }
        var mc=Minecraft.getInstance();
        if(mc.level!=null&&AllayStormRuntime.INSTANCE.feedbackState().authority()){
            var identity=AllayStormRuntime.INSTANCE.identity();
            for(int offset=0;offset<outerArrivals.size();offset+=1024){var batch=outerArrivals.subList(offset,Math.min(offset+1024,outerArrivals.size()));PacketDistributor.sendToServer(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.batch(identity.dimension(),identity.epoch(),2,batch));for(var flight:batch)outerReported.put(flight.member(),flight.cycle());}
        }
        // Publish confirmed exits before readiness from the same GPU snapshot.
        if(mc.level!=null&&completionTick!=mc.level.getGameTime()){
            completionTick=mc.level.getGameTime();
            for(var entry:completions.entrySet()){var w=AllayStormRuntime.INSTANCE.contactAuthority(entry.getKey());if(w==null)continue;
                var packet=new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(mc.level.dimension().location(),w.epoch(),w.id(),entry.getValue().toLongArray());
                if(AllayStormRuntime.INSTANCE.feedbackState().authority())PacketDistributor.sendToServer(packet);
            }completions.clear();
        }
        if(mc.level!=null&&AllayStormRuntime.INSTANCE.feedbackState().authority()){
            var ids=new java.util.HashSet<Integer>(ready.keySet());ids.addAll(flowTimes.keySet());ids.addAll(domeExits.keySet());
            for(int id:ids){var w=AllayStormRuntime.INSTANCE.contactAuthority(id);if(w==null)continue;
                var flows=flowTimes.containsKey(id)?new com.iridium126.createmanaindustry.content.allaystorm.DomeGatherState(flowTimes.get(id)):com.iridium126.createmanaindustry.content.allaystorm.DomeGatherState.EMPTY;
                boolean dome=AllayStormRuntime.INSTANCE.domeGather(id);
                if(dome&&flowVersions.getOrDefault(id,0)!=flows.revision())continue;
                var exits=domeExits.get(id);
                boolean hasExits=exits!=null&&!exits.isEmpty();
                var r=ready.get(id);var e=eligible.get(id);var c=counts.get(id);
                var plan=AllayStormRuntime.INSTANCE.wavePacket(id);
                float sample=gatherSamples.getOrDefault(id,Float.NaN);
                boolean valid=r!=null&&e!=null&&plan!=null&&Float.isFinite(sample)&&com.iridium126.createmanaindustry.content.allaystorm.StormGatherRules.valid(r,e,plan.members().length,sample,plan.startSec(),plan.assembleSec());
                if(valid&&plan.helixAttack()&&plan.helix().template()==HelixTemplate.SPEAR)valid=HelixTemplate.conesReady(r,e);
                boolean canGather=valid&&(!plan.helixAttack()||references.containsKey(id))&&c!=null&&r.cardinality()==c[0]&&e.cardinality()==c[1]&&(hasExits||!gathered.containsKey(w)||mc.level.getGameTime()-gathered.get(w)>=5);
                if(canGather||hasExits||flows.revision()>flowRevisions.getOrDefault(w,0)){
                    if(canGather)gathered.put(w,mc.level.getGameTime());flowRevisions.put(w,flows.revision());
                    PacketDistributor.sendToServer(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket(mc.level.dimension().location(),w.epoch(),id,canGather?r.toLongArray():new long[0],canGather?e.toLongArray():new long[0],flows,references.containsKey(id)?Math.round(references.get(id)[0]):0,references.containsKey(id)?references.get(id)[1]:0,tick,hasExits?exits.toLongArray():new long[0]));
                }
            }
        }

    }

    public static final StormFeedback INSTANCE=new StormFeedback(
            com.iridium126.createmanaindustry.client.particles.engine.StormParticlePorts.engine());
    private final StormFeedbackPort particles;
    private final java.util.Map<AllayStormRuntime.ContactAuthority,Long> reported=new java.util.HashMap<>();
    private boolean acceptSample(AllayStormRuntime.ContactAuthority attack,long tick){
        if(tick<=reported.getOrDefault(attack,Long.MIN_VALUE))return false;
        reported.put(attack,tick);
        return true;
    }
    public StormFeedback(StormFeedbackPort particles) {this.particles=java.util.Objects.requireNonNull(particles);}
    public void reset() {hitUntil.clear();interactionMotionTicks.clear();outerReported.clear();stormPosPending=false;stormPosIdentity=null;resetPositionClock();reported.clear();gathered.clear();flowRevisions.clear();completions.clear();completionTick=Long.MIN_VALUE;}
    public void retireWaves() {
        retireWaveReports();
    }
    /** Prune replaced identities without dropping other waves' in-flight GPU feedback. */
    public void retireWaveReports() {
        completions.keySet().removeIf(id->AllayStormRuntime.INSTANCE.contactAuthority(id)==null);
        flowRevisions.keySet().removeIf(key->!key.equals(AllayStormRuntime.INSTANCE.contactAuthority(key.id())));
        gathered.keySet().removeIf(key->!key.equals(AllayStormRuntime.INSTANCE.contactAuthority(key.id())));
        reported.keySet().removeIf(key->!key.equals(AllayStormRuntime.INSTANCE.contactAuthority(key.id())));
    }
    private long attackSequence;
    public void reportHit(int member, Vec3 hit, Vec3 memberCenter) {
        var identity = AllayStormRuntime.INSTANCE.identity();
        var level = Minecraft.getInstance().level;
        if (identity == null || level == null) return;
        PacketDistributor.sendToServer(new com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormHitPacket(
                identity.dimension(), identity.epoch(), member, ++attackSequence, hit.x, hit.y, hit.z,
                memberCenter.x, memberCenter.y, memberCenter.z));
    }

}
