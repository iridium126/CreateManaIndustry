package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;

import com.iridium126.createmanaindustry.client.allaystorm.*;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication;
import com.iridium126.createmanaindustry.client.gpu.shader.*;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import net.minecraft.client.Camera;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;

/** Display buffers have their own ownership. Simulation buffers are never interpolation targets. */
public final class ModelRenderPublication implements AutoCloseable {
    private static final class Slot {
        int pool,counter,commands,permutation,add,opaque,dispatch,feathers,parameters;
        final java.nio.ByteBuffer parameterBytes=org.lwjgl.BufferUtils.createByteBuffer(DisplayParameters.BYTES);
        long frozenGeneration=-1;
        long fence;
        float alpha,time;
    }
    private final Slot[] slots={new Slot(),new Slot(),new Slot()};
    private static final boolean SORT_STARTS_IN_SCRATCH=(ParticleBuffers.RADIX_PASSES&1)!=0;
    private static final int COMMAND_BYTES=ParticleBuffers.INDIRECT_UINTS*4, PROFILE_BYTES=COMMAND_BYTES+44;
    private static final class ProfileSlot {
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReadbackBuffer data;
        long fence,frame,generation;
        boolean lod, detailed;
        long sequence;
    }
    private final ProfileSlot[] profiles={new ProfileSlot(),new ProfileSlot(),new ProfileSlot()};
    private final java.nio.ByteBuffer profileBytes=java.nio.ByteBuffer.allocate(PROFILE_BYTES).order(java.nio.ByteOrder.nativeOrder());
    private final float[] planes=new float[24];
    private final float[] viewValues=new float[16];
    private final java.nio.IntBuffer displayBindings=org.lwjgl.BufferUtils.createIntBuffer(12);
    private final Matrix4f clip=new Matrix4f();
    private final Vector4f plane=new Vector4f();
    private int program,capacity,carrierCapacity,nextSlot;
    private int frozenEmitters,sortScratch;
    private int tileProgram;
    private boolean tileFailed,bodyTilesReady;
    private long emitterRevision=-1,emitterEpoch=-1;
    private long identityEpoch=-1;
    private long publicationId;
    private Slot selected;
    private Runnable mainPreparation;
    private int depthPyramid;
    private com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.Depth opaqueDepth;
    private Matrix4fc cullProjection;
    private final java.util.function.Function<String,String> sources;
    private final ModelPosePublication poses;
    public ModelRenderPublication(){this(null);}
    public ModelRenderPublication(java.util.function.Function<String,String> sources){
        this.sources=sources;poses=new ModelPosePublication(sources);
    }
    public record Frame(long id,int pool,int commands,int counter,int permutation,float alpha,float timeSec,
                        ParticleSpace origin,ParticleSpace effectsOrigin) {}
    private Frame frame;

    private static int buffer(long bytes){int b=GL45.glCreateBuffers();GL45.glNamedBufferData(b,Math.max(16,bytes),GL15.GL_DYNAMIC_COPY);if(GL45.glGetNamedBufferParameteri64(b,GL15.GL_BUFFER_SIZE)<bytes){GpuBufferNames.delete(b);throw new IllegalStateException("Display allocation failed");}return b;}
    private static void bind(int at,int buffer){GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,at,buffer);}
    private static void ui(int p,String name,int n){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(p,GpuUniforms.loc(p,name),n);}
    private static void flag(int p,String name,boolean b){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(p,GpuUniforms.loc(p,name),b?1:0);}
    private static void barrier(){GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT|GL43.GL_COMMAND_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT|GL42.GL_TEXTURE_FETCH_BARRIER_BIT);}
    private void phase(int phase,int groups){ui(program,"phase",phase);com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(program);GpuReplayCommands.dispatchCompute(Math.max(1,groups),1,1);barrier();}
    private void allocate(ParticleBuffers gpu){
        if(capacity==gpu.capacity()&&carrierCapacity==gpu.carrierCapacity())return;
        close();capacity=gpu.capacity();carrierCapacity=gpu.carrierCapacity();
        try{
        program=StormComputePrograms.DISPLAY.acquire(sources);
        DisplayParameters.verify(program);
        GpuProgramContract.installSamplers(program);GpuProgramContract.verify(program,"display.comp");
        frozenEmitters=buffer(GL45.glGetNamedBufferParameteri64(gpu.emitterBufferId(),GL15.GL_BUFFER_SIZE));
        long permutationBytes=(gpu.metaSlotIndex()+1L)*8;
        sortScratch=buffer(permutationBytes);
        for(Slot s:slots){s.pool=buffer(capacity*64L);s.counter=buffer(16);s.commands=buffer(ParticleBuffers.INDIRECT_UINTS*4L);
            s.permutation=buffer(permutationBytes);
            s.parameters=buffer(DisplayParameters.BYTES);s.add=buffer(capacity*4L);s.opaque=buffer(capacity*4L);s.dispatch=buffer(48);s.feathers=buffer(com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.BYTES);}
        }catch(RuntimeException|LinkageError failure){close();throw failure;}
    }
    private Slot freeSlot(){
        // These resources are exclusive to this GL command stream, never CUDA.
        // Order reuse after previous shader/texture reads on the GPU; CPU fence
        // polling must not replace interpolation with a 20 Hz simulation pool.
        Slot s=slots[nextSlot];nextSlot=(nextSlot+1)%slots.length;
        GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT|GL42.GL_TEXTURE_FETCH_BARRIER_BIT
                |GL42.GL_BUFFER_UPDATE_BARRIER_BIT|GL42.GL_UNIFORM_BARRIER_BIT|GL43.GL_COMMAND_BARRIER_BIT);
        if(s.fence!=0){GL32.glDeleteSync(s.fence);s.fence=0;}
        return s;
    }
    public Frame prepare(ParticleBuffers gpu,ParticlePrograms shaders,Publication current,Publication previous,
                         float alpha,float timeSec,Camera camera,Matrix4fc view,Matrix4fc projection){
        return prepare(gpu,shaders,current,previous,alpha,timeSec,camera,view,projection,null,alpha);
    }
    public Frame prepare(ParticleBuffers gpu,ParticlePrograms shaders,Publication current,Publication previous,
                         float alpha,float timeSec,Camera camera,Matrix4fc view,Matrix4fc projection,
                         NativeStormDisplayClock.View stormPlayback,float hexPartialTick){
        endFrame();allocate(gpu);Slot s=freeSlot();
        selected=s;
        // The command stream consumes scratch during preparation. The final
        // radix pass must leave all draw data in the selected frame slot.
        int keygenOrder=SORT_STARTS_IN_SCRATCH?sortScratch:s.permutation;
        int alternateOrder=SORT_STARTS_IN_SCRATCH?s.permutation:sortScratch;
        if(emitterRevision!=gpu.emitterRevision()||emitterEpoch!=gpu.identityEpoch()){
            long bytes=gpu.uploadedEmitterBytes();
            if(bytes>0)GpuReplayCommands.copyNamedBufferSubData(gpu.emitterBufferId(),frozenEmitters,0,0,bytes);
            emitterRevision=gpu.emitterRevision();emitterEpoch=gpu.identityEpoch();
            barrier();
        }
        s.frozenGeneration=current.generation();
        boolean history=previous!=null&&previous.generation()+1==current.generation()&&identityEpoch==gpu.identityEpoch();
        if(!history){timeSec+=(1-alpha)*.05f;alpha=1;}
        identityEpoch=gpu.identityEpoch();
        displayBindings.clear();
        displayBindings.put(current.pool()).put(gpu.previousParticleBufferId()).put(s.pool).put(current.counter())
                .put(history?previous.counter():current.counter()).put(gpu.historyBufferId()).put(s.counter).put(s.commands)
                .put(s.dispatch).put(keygenOrder).put(current.population()).put(frozenEmitters).flip();
        GpuBindings.bindBases(GL43.GL_SHADER_STORAGE_BUFFER,0,displayBindings);
        gpu.bindOrdinaryRead(program,false,current.generation());
        ParticleSpace.previous().bindDelta(program,"uHistoryDelta",ParticleSpace.current());
        ParticleSpace.previousEffects().bindDelta(program,"uEffectHistoryDelta",ParticleSpace.effects());
        ParticleSpace.effects().bindDelta(program,"uEffectsToPool",ParticleSpace.current());
        var cameraNow=camera.getPosition();var currentDelta=gpu.currentCameraOrigin().subtract(cameraNow);var previousDelta=gpu.previousCameraOrigin().subtract(cameraNow);
        DisplayParameters.write(s.parameterBytes,capacity,gpu.historyWordBase(),gpu.metaSlotIndex(),carrierCapacity,
                history?alpha:1,hexPartialTick,currentDelta,previousDelta);
        GpuReplayCommands.namedBufferSubData(s.parameters,0,s.parameterBytes);
        GpuBindings.bindBase(GL31.GL_UNIFORM_BUFFER,DisplayParameters.BINDING,s.parameters);
        GpuReplayCommands.copyNamedBufferSubData(current.commands(),s.commands,0,0,ParticleBuffers.INDIRECT_UINTS*4L);
        StarfallGpuBuffers.INSTANCE.bind(program,false);StarfallGpuBuffers.INSTANCE.bindDisplayHistory(program);
        com.iridium126.createmanaindustry.client.allaystorm.StormFormationClient.INSTANCE.bindDisplay(program);
        ui(program,"uStormPlaybackStamp",stormPlayback==null?0:stormPlayback.stamp());
        if(stormPlayback!=null){
            GpuBindings.texture(com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_MERGED_GEOMETRY,
                    GL31.GL_TEXTURE_BUFFER,stormPlayback.texture());
            GpuUniforms.setIntUniform(program,"uStormPlaybackSlot",stormPlayback.slot());
            var weights=stormPlayback.weights();
            GpuUniforms.uniform4f(program,GpuUniforms.loc(program,"uStormPlaybackWeights"),weights.older(),weights.newer(),weights.fraction(),weights.anchor());
        }
        StarfallGpuBuffers.INSTANCE.bindTexture(com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_MERGED_STARFALL);
        long nativeGameTime=StarfallGpuBuffers.INSTANCE.nativeDisplayGameTime();
        float trajectoryTime=nativeGameTime<0?timeSec:(float)(((nativeGameTime&((1L<<21)-1))-(1.-alpha))*.05);
        float trajectoryOffset=trajectoryTime-AllayStormRuntime.INSTANCE.timeSec();
        if(trajectoryOffset>52428.8f)trajectoryOffset-=104857.6f;
        if(trajectoryOffset< -52428.8f)trajectoryOffset+=104857.6f;
        StarfallGpuBuffers.INSTANCE.bindRenderClock(program,trajectoryOffset);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1f(program,GpuUniforms.loc(program,"uTimeSec"),trajectoryTime<0?trajectoryTime+104857.6f:trajectoryTime);
        bind(20,s.feathers);phase(3,1);
        GpuBindings.bind(GL43.GL_DISPATCH_INDIRECT_BUFFER,s.dispatch);ui(program,"phase",2);GpuReplayCommands.dispatchComputeIndirect(36);barrier();
        clip.set(projection).mul(view);
        for(int k=0;k<6;k++){clip.frustumPlane(k,plane);plane.normalize3();planes[k*4]=plane.x;planes[k*4+1]=plane.y;planes[k*4+2]=plane.z;planes[k*4+3]=plane.w;}
        s.alpha=history?alpha:1;
        s.time=timeSec;
        int animation=poses.begin(gpu);
        gpu.setDisplayResources(s.pool,s.commands,s.add,s.opaque,s.permutation,s.alpha);
        gpu.displayFrozenInputs(frozenEmitters,animation,poses.stamp());
        frame=new Frame(++publicationId,s.pool,s.commands,s.counter,s.permutation,s.alpha,timeSec,
                ParticleSpace.current(),ParticleSpace.effects());
        ParticleSpace.select(frame);
        var pos=frame.origin().local(camera.getPosition());
        view.get(viewValues);
        mainPreparation = () -> prepareMainLists(gpu, shaders, current, s, keygenOrder, alternateOrder,
                pos, animation);
        if (!AllayStormRuntime.INSTANCE.active()
                && !com.iridium126.createmanaindustry.client.allaystorm.lod.StormLodClient.active()) prepareMain(null, projection);
        gpu.beginBindings();
        return frame;
    }

    public void prepareMain(com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.Depth depth,
                            Matrix4fc projection) {
        if (mainPreparation == null) return;
        var prepare = mainPreparation;
        mainPreparation = null;
        opaqueDepth = depth;
        cullProjection = projection;
        var bindings = new com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState(false, true);
        bindings.capture();
        try (var textures = new com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState(4)) {
            depthPyramid = com.iridium126.createmanaindustry.client.render.scene.SceneDepthPyramid.INSTANCE.build(depth, projection);
            prepare.run();
        } finally {
            depthPyramid = 0;
            opaqueDepth = null;
            cullProjection = null;
            bindings.restore();
        }
    }

    private void configureDepthCull(int keygen,net.minecraft.world.phys.Vec3 camera) {
        GpuUniforms.setIntUniform(keygen,"cmiDepthCull",depthPyramid == 0 ? 0 : 1);
        if (depthPyramid == 0) return;
        GL45.glBindTextureUnit(4, depthPyramid);
        GL33.glBindSampler(4, com.iridium126.createmanaindustry.client.render.scene.SceneDepthPyramid.INSTANCE.sampler());
        GpuUniforms.setIntUniform(keygen,"cmiOpaqueDepth",4);
        GL41.glProgramUniform2i(keygen,GpuUniforms.loc(keygen,"cmiDepthExtent"),opaqueDepth.width(),opaqueDepth.height());
        GpuUniforms.setMat4Uniform(keygen,"cmiCullProjection",cullProjection);
        var storm = AllayStormRuntime.INSTANCE;
        var center = ParticleSpace.display().local(storm.center()).subtract(camera);
        GpuUniforms.uniform4f(keygen,GpuUniforms.loc(keygen,"cmiStormCullBounds"),(float)center.x,(float)center.y,
                (float)center.z,storm.active()?(float)(storm.radius()*1.2+16):0);

    }

    private void prepareMainLists(ParticleBuffers gpu, ParticlePrograms shaders, Publication current, Slot s,
                                  int keygenOrder,int alternateOrder,net.minecraft.world.phys.Vec3 pos,
                                  int animation) {
        float far=1;
        while(far<Math.max(16,ClientConfig.particleFadeDistance*2))far*=2;
        float timeSec=s.time;
        for(int role=1;role<=2;role++){
            gpu.beginBindings();int keygen=role==1?shaders.ordinaryKeygen():shaders.keygen();com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(keygen);
            bind(0,s.pool);bind(2,s.commands);bind(3,s.counter);bind(5,frozenEmitters);
            bind(ParticleBuffers.SORTWRITE_BINDING,keygenOrder);bind(ParticleBuffers.CARRIERSINK_BB,alternateOrder);bind(ParticleBuffers.ORDERADD_BINDING,s.add);bind(ParticleBuffers.ORDEROPAQUE_BINDING,s.opaque);
            if(role==1){gpu.bindOrdinaryRead(keygen,false,current.generation());AllayFeatherGpu.INSTANCE.publishDisplay(keygen,s.feathers);}
            else {
                gpu.bindPopulationRead(keygen,false,current.generation());
                StarfallGpuBuffers.INSTANCE.bind(keygen,false);StarfallGpuBuffers.INSTANCE.uploadUniforms(keygen);StarfallGpuBuffers.INSTANCE.bindRenderClock(keygen,timeSec-AllayStormRuntime.INSTANCE.timeSec());
                configureDepthCull(keygen, pos);
            }
            flag(keygen,"uPopulationWriteEnabled",false);
            ui(keygen,"uUpper",capacity);ui(keygen,"uPackageStaged",0);ui(keygen,"uCarrierBase",gpu.carrierBase());ui(keygen,"uCarrierLimit",carrierCapacity);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1f(keygen,GpuUniforms.loc(keygen,"uTimeSec"),timeSec);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform3f(keygen,GpuUniforms.loc(keygen,"uCamPos"),(float)pos.x,(float)pos.y,(float)pos.z);
            GL41.glProgramUniformMatrix4fv(keygen,GpuUniforms.loc(keygen,"uView"),false,viewValues);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1f(keygen,GpuUniforms.loc(keygen,"uMaxDepth"),far);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1f(keygen,GpuUniforms.loc(keygen,"uDepthLogRange"),Math.getExponent(far));
            GL41.glProgramUniform4fv(keygen,GpuUniforms.loc(keygen,"uFrustum"),planes);
            if(role==2)StormLodGpu.INSTANCE.keygen(keygen);
            GpuBindings.bind(GL43.GL_DISPATCH_INDIRECT_BUFFER,s.dispatch);
            GpuReplayCommands.dispatchComputeIndirect(role==1?0:12);barrier();
        }
        // Main-view preparation can resume after terrain and shadows restored their own bindings.
        GpuBindings.bindBase(GL31.GL_UNIFORM_BUFFER,DisplayParameters.BINDING,s.parameters);
        bind(7,s.commands);bind(8,s.dispatch);bind(9,keygenOrder);bind(20,s.feathers);phase(4,1);
        int read=keygenOrder,write=alternateOrder;
        for(int pass=0;pass<ParticleBuffers.RADIX_PASSES;pass++){
            gpu.beginBindings();gpu.clearHist();bind(2,s.commands);gpu.bindHist();gpu.bindOffsets();
            int p=shaders.radixHist();com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(p);bind(ParticleBuffers.SORTREAD_BINDING,read);ui(p,"uShift",pass*Integer.numberOfTrailingZeros(ParticleBuffers.RADIX_BINS));GpuReplayCommands.dispatchComputeIndirect(24);barrier();
            p=shaders.radixScan();com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(p);GpuReplayCommands.dispatchCompute(1,1,1);barrier();
            p=shaders.radixScatter();com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(p);bind(ParticleBuffers.SORTREAD_BINDING,read);bind(ParticleBuffers.SORTWRITE_BINDING,write);ui(p,"uShift",pass*Integer.numberOfTrailingZeros(ParticleBuffers.RADIX_BINS));GpuReplayCommands.dispatchComputeIndirect(24);barrier();int swap=read;read=write;write=swap;
        }
        if(SORT_STARTS_IN_SCRATCH)GpuReplayCommands.copyNamedBufferSubData(keygenOrder,s.permutation,gpu.metaSlotIndex()*8L,gpu.metaSlotIndex()*8L,8);
        gpu.setDisplayResources(s.pool,s.commands,s.add,s.opaque,read,s.alpha);
        com.iridium126.createmanaindustry.client.greattrick.sharedfate.SharedFateGpu.INSTANCE.publishDisplay(
                current.generation(),s.alpha,pos);
        if(animation!=0)poses.publish(gpu,s.pool,s.counter,frozenEmitters,s.commands,read,s.time,s.alpha,"display.pose");
        gpu.displayFrozenInputs(frozenEmitters,animation,poses.stamp());
        gpu.beginBindings();
    }
    // The final radix result lives in the frame slot. Once poses and carriers
    // have consumed it, the other buffer is free until the next prepare().
    // Only this frame's opaque draw may use the transient tile order.
    public void prepareBodyTiles(ParticleBuffers gpu, Camera camera) {
        if (selected==null || mainPreparation!=null || tileFailed || bodyTilesReady) return;
        try {
            if (tileProgram==0) tileProgram=StormComputePrograms.BODY_TILES.acquire(sources);
            var pos=frame.origin().local(camera.getPosition());
            gpu.beginBindings();
            GpuBindings.program(tileProgram);
            bind(0,selected.pool);
            bind(1,selected.permutation);
            bind(2,sortScratch);
            ui(tileProgram,"uTileMeta",gpu.metaSlotIndex());
            GpuUniforms.uniform3f(tileProgram,GpuUniforms.loc(tileProgram,"uTileCamera"),
                    (float)pos.x,(float)pos.y,(float)pos.z);
            GL41.glProgramUniformMatrix4fv(tileProgram,GpuUniforms.loc(tileProgram,"uTileView"),false,viewValues);
            // The radix dispatch covers all MODEL + ALPHA items with at most
            // 1024 per group. Excess groups return before reading the pool.
            GpuBindings.bind(GL43.GL_DISPATCH_INDIRECT_BUFFER,selected.dispatch);
            GpuReplayCommands.dispatchComputeIndirect(24);
            barrier();
            bodyTilesReady=true;
        } catch (RuntimeException | LinkageError failure) {
            tileFailed=true;
            com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.warn(
                    "Storm body tile ordering unavailable, retaining depth order",failure);
        } finally {
            gpu.beginBindings();
        }
    }

    public int bodyOrder(int permutation) {
        return bodyTilesReady && selected!=null && selected.permutation==permutation ? sortScratch : permutation;
    }

    public void prepareShadowPoses(int commands,int instances){
        Slot s=selected;
        if(s!=null)poses.publish(ParticleBuffers.INSTANCE,s.pool,s.counter,frozenEmitters,
                commands,instances,s.time,s.alpha,"display.pose.shadow");
    }
    public void breakHistory(){identityEpoch=-1;}
    public void endFrame(){
        ParticleSpace.release(frame);
        frame=null;
        bodyTilesReady=false;
        mainPreparation=null;
        if(selected!=null){selected.fence=GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE,0);selected=null;}
    }
    private long countSequence,completedCountSequence;
    private int stormGhostCount;
    public int stormGhostCount(){return stormGhostCount;}

    /** Draw counts come from the frozen publication, independently of simulation cadence. */
    public void captureCounts(boolean trackStorm){
        if(!trackStorm) {
            stormGhostCount=0;
            completedCountSequence=countSequence;
        }
        for(var slot:profiles)if(slot.fence!=0){
            int status=GL32.glClientWaitSync(slot.fence,0,0);
            if(status==GL32.GL_TIMEOUT_EXPIRED)continue;
            if(status!=GL32.GL_WAIT_FAILED){
                int offset=ParticleBuffers.IDX_CNT_STORM_GHOST*4;
                profileBytes.clear();
                if(!slot.detailed)profileBytes.position(offset);
                slot.data.readCompleted(slot.detailed?0:offset,slot.detailed?PROFILE_BYTES:4,profileBytes);
                if(slot.sequence>completedCountSequence){
                    completedCountSequence=slot.sequence;
                    stormGhostCount=profileBytes.getInt(offset);
                }
                if(slot.detailed) ParticleDiagnostics.INSTANCE.displayCounts(slot.frame,slot.generation,
                    profileBytes.getInt(ParticleBuffers.IDX_CNT_MODELOP*4),profileBytes.getInt(ParticleBuffers.IDX_CNT_CARRIER*4),
                    profileBytes.getInt(ParticleBuffers.IDX_CNT_GHOST*4),profileBytes.getInt(COMMAND_BYTES),
                    slot.lod?profileBytes.getInt(COMMAND_BYTES+8):0,slot.lod?profileBytes.getInt(COMMAND_BYTES+28):0,
                    profileBytes.getInt(ParticleBuffers.IDX_CNT_ADD*4),profileBytes.getInt(ParticleBuffers.IDX_CNT_SPRITE*4),profileBytes.getInt(ParticleBuffers.IDX_CNT_ALPHA*4));
            }
            GL32.glDeleteSync(slot.fence);slot.fence=0;
        }
        boolean detailed=ClientFrameCapture.INSTANCE.collecting()||ParticleDiagnostics.INSTANCE.enabled();
        if(selected==null||(!trackStorm&&!detailed))return;
        for(var slot:profiles)if(slot.fence==0){
            if(slot.data==null)slot.data=new com.iridium126.createmanaindustry.client.gpu.buffer.GpuReadbackBuffer(PROFILE_BYTES);
            int target=slot.data.id(),lod=detailed?StormLodGpu.INSTANCE.displayCommands(selected.frozenGeneration):0;
            GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            slot.detailed=detailed;
            slot.sequence=++countSequence;
            if(!trackStorm)completedCountSequence=countSequence;
            if(detailed){
                GpuReplayCommands.copyNamedBufferSubData(selected.commands,target,0,0,COMMAND_BYTES);
                GpuReplayCommands.copyNamedBufferSubData(selected.feathers,target,3*4,COMMAND_BYTES,4);
                if(lod!=0)GpuReplayCommands.copyNamedBufferSubData(lod,target,0,COMMAND_BYTES+4,40);
            }else{
                int offset=ParticleBuffers.IDX_CNT_STORM_GHOST*4;
                GpuReplayCommands.copyNamedBufferSubData(selected.commands,target,offset,offset,4);
            }
            slot.frame=com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.renderFrameToken();
            slot.generation=selected.frozenGeneration;slot.lod=lod!=0;slot.fence=GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE,0);
            return;
        }
    }
    @Override public void close(){
        endFrame();poses.close();
        stormGhostCount=0;
        countSequence=completedCountSequence=0;
        for(var slot:profiles){if(slot.fence!=0)GL32.glDeleteSync(slot.fence);slot.fence=0;if(slot.data!=null)slot.data.close();slot.data=null;}
        for(Slot s:slots){
            if(s.fence!=0)GL32.glDeleteSync(s.fence);s.fence=0;
            for(int id:new int[]{s.pool,s.counter,s.commands,s.permutation,s.add,s.opaque,s.dispatch,s.feathers,s.parameters})GpuBufferNames.delete(id);
            s.pool=s.counter=s.commands=s.permutation=s.add=s.opaque=s.dispatch=s.feathers=s.parameters=0;s.frozenGeneration=-1;
        }
        GpuBufferNames.delete(sortScratch);sortScratch=0;
        GpuBufferNames.delete(frozenEmitters);frozenEmitters=0;emitterRevision=emitterEpoch=-1;
        GpuPrograms.delete(tileProgram);tileProgram=0;tileFailed=false;
        GpuPrograms.delete(program);program=capacity=carrierCapacity=nextSlot=0;identityEpoch=-1;
    }
}
