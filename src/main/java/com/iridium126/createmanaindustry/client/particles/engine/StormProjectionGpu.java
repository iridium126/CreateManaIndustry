package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers;
import com.iridium126.createmanaindustry.client.allaystorm.StormRingClient;
import com.iridium126.createmanaindustry.content.allaystorm.StarfallColumns;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuProgramContract;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.NativeStormSimulation;
import org.lwjgl.opengl.*;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;

/** GL rendering projection of the native Storm, using the existing model allocator and history. */
final class StormProjectionGpu implements AutoCloseable {
    private final String shaderSource;
    StormProjectionGpu(){this(null);}
    StormProjectionGpu(String shaderSource){this.shaderSource=shaderSource;}
    private static final int MEMBERS=131072;
    private int program, map, args, stamp;
    private long sequence, identity, resourceEpoch;
    private long ownerEpoch,candidateOwnerEpoch,shownOwnerEpoch;
    private long shownSequence, shownIdentity;
    private long candidateSequence, candidateIdentity, candidateEpoch;
    private long candidateGameTime = Long.MIN_VALUE, committedGameTime = Long.MIN_VALUE;

    long committedGameTime() { return committedGameTime; }
    private final int[] playback=new int[2];
    private final int[] playbackViews=new int[2];
    private final NativeStormDisplayClock clock=new NativeStormDisplayClock();
    private int playbackBank,playbackStamp;
    private long playbackSequence,playbackIdentity,playbackEpoch;
    private long playbackOwnerEpoch;
    private int playbackGeneration;

    NativeStormDisplayClock.View playback(double logicalTick,boolean paused){
        if(playbackIdentity==0||playbackStamp==0)return null;
        var weights=clock.sample(logicalTick,System.nanoTime(),paused);
        ClientFrameCapture.INSTANCE.nativeDisplaySample(playbackSequence,logicalTick-clock.latestTick(),clock.held(),paused);
        return new NativeStormDisplayClock.View(playbackViews[playbackBank],playbackStamp,weights);
    }

    private void ensure(){
        if(program!=0)return;
        try{
            program=GpuShaderCompiler.compute("native storm projection","#version 450 core\n"+
                    ParticlePrograms.commonPrelude()+(shaderSource==null?ParticlePrograms.loadParticlePlain("storm_projection.comp"):shaderSource));
            GpuProgramContract.installSamplers(program);
            GpuProgramContract.verify(program,"storm_projection.comp");
            map=GL45.glCreateBuffers();
            GL45.glNamedBufferData(map,MEMBERS*16L,GL15.GL_DYNAMIC_COPY);
            if(GL45.glGetNamedBufferParameteri64(map,GL15.GL_BUFFER_SIZE)!=MEMBERS*16L)
                throw new IllegalStateException("Native Storm projection map allocation failed");
            clearMap();
            args=GL45.glCreateBuffers();
            GL45.glNamedBufferData(args,12L,GL15.GL_DYNAMIC_COPY);
            for(int i=0;i<playback.length;i++){
                playback[i]=GL45.glCreateBuffers();
                GL45.glNamedBufferData(playback[i],MEMBERS*64L,GL15.GL_DYNAMIC_COPY);
                GpuReplayCommands.clearNamedBufferData(playback[i],GL30.GL_R32UI,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,(java.nio.IntBuffer)null);
                playbackViews[i]=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
                GL45.glTextureBuffer(playbackViews[i],GL30.GL_RGBA32UI,playback[i]);
            }
        }catch(RuntimeException|LinkageError failure){close();throw failure;}
    }
    private void clearMap(){
        GpuReplayCommands.clearNamedBufferData(map,GL30.GL_R32UI,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,(java.nio.IntBuffer)null);
    }
    void stage(ParticleBuffers gpu,int current,int previous,int emitter,NativeStormSimulation.FrozenDisplay display,int traitsStamp){
        if(emitter<0)display=null;
        candidateGameTime = display == null ? Long.MIN_VALUE : display.gameTime();
        if(display==null&&identity==0){candidateSequence=candidateIdentity=0;return;}
        ensure();
        if(++stamp==0){clearMap();stamp=1;}
        candidateSequence=display==null?0:display.sequence();
        candidateIdentity=display==null?0:display.identity();
        candidateEpoch=gpu.identityEpoch();
        candidateOwnerEpoch=display==null?0:display.epoch();
        boolean reusable=candidateIdentity!=0&&candidateIdentity==identity&&candidateEpoch==resourceEpoch&&candidateOwnerEpoch==ownerEpoch;
        boolean continuous=reusable&&candidateSequence>=sequence&&candidateSequence-sequence<=1;
        GpuUniforms.setIntUniform(program,"uPlaybackWrite",0);
        ParticleSpace.stagedEffects().bindDelta(program,"uDeathOffset",ParticleSpace.staged());
        var starfall=StarfallGpuBuffers.INSTANCE;
        GpuBindings.program(program);
        StormRingClient.INSTANCE.bind(program,display==null?0:StarfallColumns.clock(display.gameTime()),
                display!=null&&(!reusable||candidateSequence>sequence));
        gpu.bindParticleRead(0);gpu.bindParticleWrite(1);
        gpu.bindCounter(ParticleBuffers.COUNTER_BB,current);
        gpu.bindPrevCounter(ParticleBuffers.PREVCOUNTER_BINDING,previous);
        gpu.bindMemberMap();gpu.bindIdentities(program);gpu.bindUpdateCapacity(program);
        gpu.bindCorrections();
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setUIntUniform(program,"uStormTraitsStamp",traitsStamp);
        gpu.bindEmitters(ParticleBuffers.EMITTER_BB);
        boolean poseReady=starfall.nativeProjectionReady();
        if(poseReady){
            starfall.bind(program,true);
            if(display!=null)starfall.nativeDisplayGameTime(display.gameTime());
        }
        GpuUniforms.setIntUniform(program,"uProjectionPoseReady",poseReady?1:0);
        GpuUniforms.setFloatUniform(program,"uProjectionPoseStep",reusable?
                (float)Math.clamp((candidateSequence-sequence)*.05,0,.25):0);
        bind(STORM_PROJECTION_INPUT_BINDING,display==null?0:display.buffer());
        bind(STORM_PROJECTION_DISPATCH_BINDING,args);bind(STORM_PROJECTION_MAP_BINDING,map);
        GpuUniforms.setUIntUniform(program,"uProjectionStamp",stamp);
        GpuUniforms.setUIntUniform(program,"uEmitter",Math.max(0,emitter));
        GpuUniforms.setIntUniform(program,"uProjectionPresent",display!=null&&emitter>=0?1:0);
        GpuUniforms.setIntUniform(program,"uProjectionReuse",reusable?1:0);
        GpuUniforms.setIntUniform(program,"uProjectionContinuous",continuous?1:0);
        pair("uProjectionSequence",candidateSequence);pair("uProjectionTick",display==null?0:display.tick());
        pair("uProjectionIdentity",candidateIdentity);
        pair("uProjectionShown",candidateIdentity==shownIdentity&&candidateOwnerEpoch==shownOwnerEpoch?shownSequence:0);
        gpu.bindDispatch();phase(0);gpu.dispatch(ParticleBuffers.STORM_DISPATCH);AllayAnimationGpu.barrier();
        if(display!=null&&emitter>=0){
            phase(1);GpuReplayCommands.dispatchCompute(1,1,1);
            GpuReplayCommands.memoryBarrier(GL43.GL_COMMAND_BARRIER_BIT|GL43.GL_SHADER_STORAGE_BARRIER_BIT);
            phase(2);GpuBindings.bind(GL43.GL_DISPATCH_INDIRECT_BUFFER,args);
            GpuReplayCommands.dispatchComputeIndirect(0);AllayAnimationGpu.barrier();
        }
        phase(3);gpu.bindDispatch();gpu.dispatch(ParticleBuffers.STORM_DISPATCH);AllayAnimationGpu.barrier();
    }
    /** Ingest every completed sample before rendering, independently of the 20 Hz pool projection. */
    void receive(long epoch,NativeStormSimulation.FrozenDisplay display){
        ensure();
        boolean same=playbackIdentity==display.identity()&&playbackEpoch==epoch&&playbackOwnerEpoch==display.epoch();
        if(same&&display.sequence()<=playbackSequence)return;
        // World time is authoritative gameplay metadata, but may repeat or rewind on time-sync packets.
        var edge=clock.transition(display.sequence(),display.tick(),same);
        if(same&&display.sequence()>playbackSequence+1)ClientFrameCapture.INSTANCE.nativeDisplayGap(display.sequence()-playbackSequence-1);
        if(++playbackGeneration==0){
            for(int buffer:playback)GpuReplayCommands.clearNamedBufferData(buffer,GL30.GL_R32UI,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,(java.nio.IntBuffer)null);
            playbackGeneration=1;same=false;
        }
        GpuBindings.program(program);
        bind(STORM_PROJECTION_INPUT_BINDING,display.buffer());
        bind(STORM_PROJECTION_DISPATCH_BINDING,args);
        bind(STORM_PROJECTION_MAP_BINDING,map);
        bind(13,playback[playbackBank]);bind(15,playback[1-playbackBank]);
        GpuUniforms.setIntUniform(program,"uProjectionPresent",1);
        pair("uProjectionSequence",display.sequence());pair("uProjectionTick",display.tick());pair("uProjectionIdentity",display.identity());
        GpuUniforms.setUIntUniform(program,"uProjectionStamp",playbackGeneration);
        GpuUniforms.setUIntUniform(program,"uPlaybackPriorStamp",same?playbackStamp:0);
        GpuUniforms.setIntUniform(program,"uPlaybackWrite",1);
        GpuUniforms.setIntUniform(program,"uPlaybackContinuous",edge.continuous()?1:0);
        GpuUniforms.setIntUniform(program,"uPlaybackNewAnchor",edge.newAnchor()?1:0);
        var w=edge.source();GpuUniforms.uniform4f(program,GpuUniforms.loc(program,"uPlaybackSource"),w.oldest(),w.previous(),w.current(),w.anchor());
        phase(1);GpuReplayCommands.dispatchCompute(1,1,1);
        GpuReplayCommands.memoryBarrier(GL43.GL_COMMAND_BARRIER_BIT|GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        phase(4);GpuBindings.bind(GL43.GL_DISPATCH_INDIRECT_BUFFER,args);GpuReplayCommands.dispatchComputeIndirect(0);AllayAnimationGpu.barrier();
        playbackBank=1-playbackBank;playbackStamp=playbackGeneration;
        playbackSequence=display.sequence();playbackIdentity=display.identity();playbackEpoch=epoch;
        playbackOwnerEpoch=display.epoch();
        clock.commit(playbackSequence,display.tick(),same,edge);
        ClientFrameCapture.INSTANCE.nativeDisplayReceived(display.sequence(),display.tick(),display.completedNanos());
    }
    private static void bind(int slot,int buffer){GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,slot,buffer);}
    private void phase(int phase){GpuUniforms.setUIntUniform(program,"uPhase",phase);}
    private void pair(String name,long value){
        GpuUniforms.uniform2ui(program,GpuUniforms.loc(program,name),(int)value,(int)(value>>>32));
    }
    void commit(NativeStormSimulation owner){
        committedGameTime = candidateGameTime;
        sequence=candidateSequence;identity=candidateIdentity;resourceEpoch=candidateEpoch;
        ownerEpoch=candidateOwnerEpoch;
        if(sequence==0)return;
        shownSequence=identity==shownIdentity&&ownerEpoch==shownOwnerEpoch?Math.max(shownSequence,sequence):sequence;
        shownIdentity=identity;
        shownOwnerEpoch=ownerEpoch;
        owner.displayCommitted(shownIdentity,shownSequence);
    }
    @Override public void close(){
        GpuPrograms.delete(program);GpuBufferNames.delete(map);GpuBufferNames.delete(args);
        for(int i=0;i<playback.length;i++){
            com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteTexture(playbackViews[i]);playbackViews[i]=0;
            GpuBufferNames.delete(playback[i]);playback[i]=0;
        }
        playbackBank=playbackStamp=playbackGeneration=0;
        playbackSequence=playbackIdentity=playbackEpoch=0;
        playbackOwnerEpoch=ownerEpoch=candidateOwnerEpoch=shownOwnerEpoch=0;
        program=map=args=stamp=0;sequence=identity=resourceEpoch=candidateSequence=candidateIdentity=candidateEpoch=0;
        shownSequence=shownIdentity=0;
        candidateGameTime = committedGameTime = Long.MIN_VALUE;
    }
}
