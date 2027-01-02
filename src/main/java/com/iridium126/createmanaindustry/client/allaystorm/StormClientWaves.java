package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.AllayDome;
import com.iridium126.createmanaindustry.content.allaystorm.StormAttack;
import com.iridium126.createmanaindustry.content.allaystorm.HelixTemplate;
import com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormWaveUpdate;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.ContactAuthority;
import static com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.MAX_WAVES;

/** Owns attack slots, completion masks and their GL and native projections. */
final class StormClientWaves {
    private final AllayStormRuntime runtime;

    StormClientWaves(AllayStormRuntime runtime) {
        this.runtime = runtime;
    }

    private static final class WaveClient {
        ContactAuthority feedbackIdentity;
        int[] gatherCounts=new int[4];
        boolean alive,simulated;int slotIdx=-1,waveId,targetEntityId;long epoch;
        com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket packet;
        final java.util.BitSet completed=new java.util.BitSet();
        java.util.BitSet effective;
        long effectiveRevision=-1;
        final float[] bounds=new float[6];boolean windowReady;
        boolean startSound,lockSound,releaseSound;
    }
    private final WaveClient[] waveSlots=new WaveClient[MAX_WAVES];
    private final com.iridium126.createmanaindustry.content.allaystorm.StormWaveSlots waveLifecycle = new com.iridium126.createmanaindustry.content.allaystorm.StormWaveSlots(MAX_WAVES);
    private final com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[] starfallSnapshots=new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[MAX_WAVES];
    private final StarfallGpuBuffers starfallGpu=StarfallGpuBuffers.INSTANCE;
    private final com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[] nativeCollisionWaves=
            new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket[MAX_WAVES];
    private boolean starfallDirty=true;private String lastHelixAbort="none";
    private int lastGatherId,lastGatherKind,lastGatherAbort;private int[] lastGatherCounts=new int[4];

    boolean anyWaveActive(){for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort())return true;return false;}
    void outer(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket packet){
        var identity=runtime.identity();if(identity==null||!identity.dimension().equals(packet.dimension())||identity.epoch()!=packet.epoch())return;
        starfallGpu.outer(packet);
        if(runtime.nativeInputs()!=null)runtime.nativeInputs().outer(packet);
        if(packet.operation()==1)StormFeedback.INSTANCE.outerReleased(packet);
    }
    void completeAttack(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket packet){
        var identity=runtime.identity();if(identity==null||!identity.dimension().equals(packet.dimension())||identity.epoch()!=packet.epoch())return;
        var wave=findWaveById(packet.id());if(wave==null)return;
        var delta=java.util.BitSet.valueOf(packet.ranks());delta.andNot(wave.completed);wave.completed.or(delta);
        if (delta.isEmpty()) return;
        wave.effectiveRevision = -1;
        if (runtime.nativeInputs() != null) runtime.nativeInputs().release(wave.slotIdx, wave.packet, delta);
        if (wave.simulated) StormCollisionRuntime.completed(wave.packet, delta.toLongArray());
        starfallGpu.completed(packet.id(), delta);
        if (wave.completed.cardinality() == wave.packet.members().length) {
            wave.alive = false;
            waveLifecycle.complete(wave.waveId);
            starfallSnapshots[wave.slotIdx] = null;
            starfallDirty = true;
        }
    }
    void applyColumn(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket p){
        var mc=Minecraft.getInstance();if(mc.level==null||!mc.level.dimension().location().equals(p.dimension()))return;
        boolean replacement=findWaveById(p.id())==null;
        applyWave(p.snapshot(),p);
        var wave=findWaveById(p.id());
        if(replacement&&p.resume()&&wave!=null){starfallGpu.columnWaiting(wave.slotIdx,p.id(),true);wave.lockSound=true;starfallDirty=true;}
    }
    com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket columnPacket(int id){var wave=findWaveById(id);return wave==null||!wave.packet.column()||wave.packet.abort()?null:wave.packet;}
    int columnSlot(int id){var wave=findWaveById(id);return wave==null?-1:wave.slotIdx;}
    java.util.BitSet columnCompleted(int id){var wave=findWaveById(id);return wave==null?new java.util.BitSet():(java.util.BitSet)wave.completed.clone();}
    void columnRestored(int id,int token){var wave=findWaveById(id);if(wave==null)return;starfallGpu.columnWaiting(wave.slotIdx,id,false);starfallGpu.columnRestoreToken(wave.slotIdx,id,token);starfallDirty=true;}
    void applyWaveUpdate(StormWaveUpdate update) {
        var wave = findWaveById(update.id());
        if (wave == null || !wave.alive) return;
        var merged = update.merge(wave.packet);
        if (merged != null) applyWave(merged);
    }

    void applyWave(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket p){
        applyWave(p,null);
    }
    private void applyWave(com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket p,
                           com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket column){
        if (!runtime.active() || runtime.identity() == null || p.epoch() != runtime.identity().epoch()) return;
        var update = waveLifecycle.apply(p, runtime.timeSec());
        for (int slot = 0; slot < MAX_WAVES; slot++)
            if (waveLifecycle.packet(slot) == null && waveSlots[slot] != null && waveSlots[slot].alive) {
                waveSlots[slot].alive = false;
                starfallDirty = true;
            }
        if (update == null) return;
        if(runtime.nativeInputs()!=null)runtime.nativeInputs().attack(update.slot(),update.packet(),update.replacement(),column,runtime.timeSec());
        WaveClient w = waveSlots[update.slot()];
        if (update.replacement()) {
            w = new WaveClient(); w.slotIdx = update.slot(); waveSlots[update.slot()] = w;
        }
        if(p.event()==0&&!p.abort())StormCollisionRuntime.claimed(update.packet());
        w.packet = update.packet();
        w.effectiveRevision=-1;
        if (p.abort()) {
            if(w.simulated&&(w.packet.helixAttack()||w.packet.dome()||w.packet.column())){var all=new java.util.BitSet();all.set(0,w.packet.members().length);all.andNot(w.completed);StormCollisionRuntime.completed(w.packet,all.toLongArray());}
            if(w.packet.helixAttack()||w.packet.dome()){lastGatherId=w.waveId;lastGatherKind=w.packet.attackType();lastGatherAbort=p.fallbackReason();lastGatherCounts=w.gatherCounts.clone();}
            if (w.packet.helixAttack()) lastHelixAbort = switch(p.fallbackReason()) {
                case 5 -> "blocked"; case 6 -> "target-lost"; case 7 -> "aim-timeout"; case 8 -> "unsafe-route"; default -> "aborted";
            };
            starfallDirty = true;
            return;
        }
        if(p.helixAttack()){java.util.Arrays.fill(w.bounds,0,3,Float.POSITIVE_INFINITY);java.util.Arrays.fill(w.bounds,3,6,Float.NEGATIVE_INFINITY);float pad=p.helix().radius()*1.6f+4;for(int i=0;i<48;i++)for(int axis=0;axis<3;axis++){float v=p.helix().samples()[i*4+axis];w.bounds[axis]=Math.min(w.bounds[axis],v-pad);w.bounds[axis+3]=Math.max(w.bounds[axis+3],v+pad);}}
        w.alive=true;w.waveId=p.waveId();w.epoch=p.epoch();w.targetEntityId=p.targetEntityId();starfallDirty=true;
        if(w.feedbackIdentity==null||w.feedbackIdentity.id()!=w.waveId||w.feedbackIdentity.epoch()!=w.epoch)w.feedbackIdentity=new ContactAuthority(w.waveId,w.epoch);
        if(w.packet.completedRanks().length>0)completeAttack(new com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket(runtime.identity().dimension(),w.epoch,w.waveId,w.packet.completedRanks()));
        StormFeedback.INSTANCE.retireWaveReports();
    }
    private WaveClient findWaveById(int id){for(var w:waveSlots)if(w!=null&&w.alive&&w.waveId==id)return w;return null;}
    void clearWaveState(){starfallGpu.clearCargo();StormRingClient.INSTANCE.clear();StormFormationClient.INSTANCE.reset();StormFeedback.INSTANCE.clearOuterReports();java.util.Arrays.fill(navigationStats,0);java.util.Arrays.fill(depenetrationStats,0);ColumnSnapshotClient.INSTANCE.clear();StormCollisionRuntime.clearReturns();waveLifecycle.clear();lastHelixAbort="none";lastGatherId=0;lastGatherAbort=0;java.util.Arrays.fill(lastGatherCounts,0);java.util.Arrays.fill(waveSlots,null);java.util.Arrays.fill(starfallSnapshots,null);StormFeedback.INSTANCE.retireWaves();starfallDirty=true;starfallGpu.invalidate();}
    void refreshWaves(){
        waveLifecycle.retire(runtime.timeSec());
        starfallGpu.resetUniforms();
        for(int slot=0;slot<MAX_WAVES;slot++){
            var w=waveSlots[slot];if(w==null||!w.alive){starfallSnapshots[slot]=null;continue;}
            if(com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(runtime.timeSec(),w.packet.diveUntilSec())>0){if(w.simulated&&!w.packet.abort()&&(w.packet.helixAttack()||w.packet.dome()||w.packet.column())){var all=new java.util.BitSet();all.set(0,w.packet.members().length);all.andNot(w.completed);StormCollisionRuntime.completed(w.packet,all.toLongArray());}w.alive=false;starfallDirty=true;starfallSnapshots[slot]=null;continue;}
            var p=w.packet;starfallSnapshots[slot]=p;
            var mc=Minecraft.getInstance();
            if(!p.column()&&!p.abort()&&mc.level!=null){
                float startAge = StormAttackMembers.elapsed(runtime.timeSec(), p.startSec());
                if (!w.startSound && startAge >= 0) {
                    w.startSound = true;
                    if (startAge < .5f) StormAudio.play(StormAudio.Cue.BLOOM, p.crownX(), p.crownY(), p.crownZ(), .65f);
                }
                if (p.event() == StormAttack.EVENT_LOCK) {
                    float lockAge = StormAttackMembers.elapsed(runtime.timeSec(), p.lockSec());
                    if (!w.lockSound && lockAge >= 0) {
                        w.lockSound = true;
                        if (lockAge < .5f) StormAudio.play(StormAudio.Cue.BLOOM, p.centerX(), p.centerY() + p.crownRadius(), p.centerZ(), 1);
                    }
                    float phaseStart = p.helixAttack() ? p.helix().thrust() : AllayDome.warningStart(p.lockSec(), p.crownRadius(), 0);
                    float age = StormAttackMembers.elapsed(runtime.timeSec(), phaseStart);
                    if (!w.releaseSound && age >= 0) {
                        w.releaseSound = true;
                        if (age < .2f) StormAudio.play(StormAudio.Cue.TIDE, p.centerX(), p.centerY() + 6, p.centerZ(), 1);
                    }
                }
            }
            if(slot<4)starfallGpu.waveUniform(slot,p.waveSeed(),p.startSec(),p.diveUntilSec(),p.waveId(),p.swordTier());
            if(p.column()){w.windowReady=!p.abort();starfallGpu.columnReady(slot,w.windowReady);}
            else if(p.helixAttack()){w.windowReady=!p.abort();}

        }
        StormCollisionRuntime.refresh(runtime.active(),runtime.center(),(float)runtime.radius(),starfallSnapshots);
        if(starfallDirty){starfallGpu.rebuild(starfallSnapshots);starfallDirty=false;}for(var w:waveSlots)if(w!=null&&w.alive&&w.packet.helixAttack())starfallGpu.helixReady(w.slotIdx,w.windowReady);
    }

    /** GPU-confirmed touchdown feedback, merged by column ID and capped per game tick. */
    void columnTouchSound(ParticleSpace origin,int id,float x,float y,float z){
        var w=findWaveById(id);var mc=Minecraft.getInstance();
        if(w==null||!w.packet.column()||w.packet.abort()||w.lockSound||mc.level==null)return;
        w.lockSound=true;
        StormAudio.play(StormAudio.Cue.GLINT, origin.x() + x, origin.y() + y, origin.z() + z, 1);
    }


    private final float[] depenetrationStats=new float[6];
    void depenetrationProgress(int offset,float a,float b,float c,float d){depenetrationStats[offset]=a;depenetrationStats[offset+1]=b;if(offset==0){depenetrationStats[2]=c;depenetrationStats[3]=d;}}
    private final float[] navigationStats=new float[6];
    void navigationProgress(int offset,float a,float b,float c,float d){navigationStats[offset]=a;navigationStats[offset+1]=b;if(offset==0){navigationStats[2]=c;navigationStats[3]=d;}}
    boolean domeGather(int id){var w=findWaveById(id);return w!=null&&w.packet.dome();}
    com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket wavePacket(int id){var wave=findWaveById(id);return wave==null||!wave.alive||wave.packet.abort()?null:wave.packet;}
    void gatherProgress(int id,int[] counts){var w=findWaveById(id);if(w!=null)w.gatherCounts=counts;}
    /** CPU contract stage only; per-member GPU phase is preserved by profile capture. */
    String profileAttackStages(){
        var out=new StringBuilder();
        for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort()){
            var p=w.packet;out.append(w.waveId).append(':');
            if(p.helixAttack()){
                var h=p.helix();float now=p.startSec()+com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(runtime.timeSec(),p.startSec());
                out.append(h.template()==HelixTemplate.SPEAR?"helix/spear/":"helix/").append(now<p.assembleSec()?"assemble":!p.locked()?(now<h.charge()?"approach":"charge"):now<h.thrust()?"locked":now<h.finish()?"thrust":"return");
            }else out.append("dome/").append(p.locked()?"locked-contract":"assemble-contract");
            out.append(';');
        }return out.toString();
    }
    String attackStatus(){
        int domes=0,helices=0,members=0;
        var stages=new StringBuilder();
        for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort()){
            var p=w.packet;members+=p.members().length;
            stages.append("\nStorm #").append(w.waveId).append(": ");
            if(p.helixAttack()){helices++;var h=p.helix();float now=p.startSec()+com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(runtime.timeSec(),p.startSec());
                String stage=now<p.assembleSec()?"assemble":!p.locked()?(now<h.charge()?"approach":"charge"):now<h.thrust()?"locked":now<h.finish()?"thrust":"return";
                stages.append(h.template()==HelixTemplate.SPEAR?"helix/spear ":"helix ").append(stage).append("; window=").append(w.windowReady?"ready":"pending");
            }else{domes++;stages.append("dome ").append(p.locked()?"contract":"assemble");}
            if((p.helixAttack()||p.dome())&&!p.locked())stages.append("; gather ready/eligible/blocked/unknown=")
                    .append(w.gatherCounts[0]).append('/').append(w.gatherCounts[1]).append('/').append(w.gatherCounts[2]).append('/').append(w.gatherCounts[3]);
            if(p.fallbackReason()!=0)stages.append("; fallback=").append(p.fallbackReason()==1?"too-few":p.fallbackReason()==2?"terrain":p.fallbackReason()==3?"helix-arms":p.fallbackReason()==4?"helix-route":"helix-blocked");
        }
        String navigation=com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.namedValues(new String[]{"queries","nodes","fallback","reconnect","wait","active"},navigationStats);
        String escape=com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.namedValues(new String[]{"embedded","corrected","noExit","unknown","wait","distance"},depenetrationStats);
        if(members==0&&navigation.isEmpty()&&escape.isEmpty()&&lastHelixAbort.equals("none")&&lastGatherAbort==0&&!StormCollisionRuntime.active())return "";
        var out=new StringBuilder("Storm live: waves helix/dome=").append(helices).append('/').append(domes)
                .append("; members=").append(members).append("; upload total=").append(com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.bytes(starfallGpu.uploadedBytes())).append(stages);
        if(!navigation.isEmpty())out.append("\nStorm navigation: ").append(navigation);
        if(!escape.isEmpty())out.append("\nStorm depenetration: ").append(escape);
        if(!lastHelixAbort.equals("none"))out.append("\nStorm last helix abort: ").append(lastHelixAbort);
        if(lastGatherAbort!=0)out.append("\nStorm last gather abort: wave=").append(lastGatherId).append("; kind=").append(lastGatherKind).append("; reason=").append(lastGatherAbort)
                .append("; ready/eligible/blocked/unknown=").append(lastGatherCounts[0]).append('/').append(lastGatherCounts[1]).append('/').append(lastGatherCounts[2]).append('/').append(lastGatherCounts[3]);
        if(domes>0)out.append("\nStorm dome: ").append(starfallGpu.domeResourceStatus());
        if(StormCollisionRuntime.active())out.append('\n').append(StormCollisionRuntime.profilingReport());
        return out.toString();
    }
    int carrierCount(){int count=starfallGpu.cargoCount();for(var w:waveSlots)if(w!=null&&w.alive&&!w.packet.abort())count+=w.packet.members().length;return count;}

    void commitWaves(){starfallGpu.commit();for(var w:waveSlots)if(w!=null&&w.alive){w.simulated=true;}}
    int waveFeedbackMask(Vec3 before,Vec3 after,int player){
        int mask=0;
        for(int slot=0;slot<MAX_WAVES;slot++){
            var wave=waveSlots[slot];if(wave==null||!wave.alive||wave.packet.abort())continue;
            var packet=wave.packet;
            // A moving target can enter and leave the broad-phase box in one
            // tick. Keep the whole swept bound; the GPU tests the true radius.
            boolean candidate;
            if(packet.helixAttack()){
                var b=wave.bounds;
                candidate=packet.locked()&&overlaps(before,after,b[0],b[1],b[2],b[3],b[4],b[5]);
            }else if(packet.column()){
                var p=packet.landings();
                candidate=overlaps(before,after,p[0]-16,p[1]-5,p[2]-16,p[0]+16,p[1]+5,p[2]+16);
            }else{
                double x=packet.centerX(),y=packet.centerY(),z=packet.centerZ(),r=packet.crownRadius()+4;
                candidate=packet.locked()&&overlaps(before,after,x-r,y-3,z-r,x+r,y+r,z+r);
            }
            if(candidate)mask|=slot<4?1<<slot:16;
        }
        boolean outer=runtime.nativeInputs()==null?starfallGpu.hasOuter():runtime.nativeInputs().hasOuter();
        if((runtime.ringAuthority()&&anyWaveActive())||StormCollisionRuntime.returning()||outer||ColumnSnapshotClient.INSTANCE.restoring())mask|=31;
        return mask;
    }
    private static boolean overlaps(Vec3 a,Vec3 b,double x0,double y0,double z0,double x1,double y1,double z1){
        return Math.max(a.x,b.x)>=x0&&Math.min(a.x,b.x)<=x1
            &&Math.max(a.y,b.y)>=y0&&Math.min(a.y,b.y)<=y1
            &&Math.max(a.z,b.z)>=z0&&Math.min(a.z,b.z)<=z1;
    }
    boolean acceptsContactNow(int id,float hitTime){
        var wave=findWaveById(id);var level=Minecraft.getInstance().level;
        if(wave==null||wave.packet.abort()||level==null||!Float.isFinite(hitTime))return false;
        return com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(hitTime,wave.packet.startSec())>=0
            &&com.iridium126.createmanaindustry.content.allaystorm.StormAttackMembers.elapsed(hitTime,wave.packet.diveUntilSec())<0;
    }
    void stageNativeColumnRestore(com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket packet){
        if(runtime.nativeInputs()==null)return;
        var wave=findWaveById(packet.id());
        if(wave!=null&&wave.packet.column())runtime.nativeInputs().restore(wave.slotIdx,wave.packet,packet);
    }
    ContactAuthority contactAuthority(int id) {var wave=findWaveById(id);return wave==null||wave.packet.abort()?null:wave.feedbackIdentity;}
    java.util.BitSet nativeEffectiveRoster(int id){
        var wave=findWaveById(id);
        if(wave==null||wave.packet.abort())return new java.util.BitSet();
        wave.simulated=true;
        if(wave.effectiveRevision==runtime.memberLifeRevision())return wave.effective;
        var members=wave.packet.members();
        var effective=new java.util.BitSet(members.length);
        for(int rank=0;rank<members.length;rank++)
            if(!wave.completed.get(rank)&&runtime.livingMember(members[rank]))effective.set(rank);
        wave.effective=effective;wave.effectiveRevision=runtime.memberLifeRevision();
        return effective;
    }
    void nativeColumnSimulated(int id){var wave=findWaveById(id);if(wave!=null)wave.simulated=true;}

    void invalidateProjection() { starfallDirty = true; }

    void captureTerrain() {
        for (int i = 0; i < waveSlots.length; i++) {
            var wave = waveSlots[i];
            nativeCollisionWaves[i] = wave != null && wave.alive && !wave.packet.abort() ? wave.packet : null;
        }
        StormCollisionRuntime.refresh(true, runtime.center(), (float) runtime.radius(), nativeCollisionWaves);
        StormCollisionRuntime.captureForNativeTick();
    }
}
