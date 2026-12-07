package com.iridium126.createmanaindustry.client.greattrick.partition;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;

import com.iridium126.createmanaindustry.client.particles.engine.*;

import com.iridium126.createmanaindustry.client.greattrick.PartitionClient;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.iridium126.createmanaindustry.client.particles.emitter.EmitterSpec;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import java.nio.ByteBuffer;
import java.util.*;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/** One batch of analytic faces/edges, one shared conjure material, no CPU particles or GPU readback. */
public final class PartitionGpu implements AutoCloseable {
    public static final PartitionGpu INSTANCE=new PartitionGpu();
    private static final java.util.function.Function<String,String> SOURCES=com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources.loader("createmanaindustry","shaders/particles/");
    private final com.iridium126.createmanaindustry.client.gpu.shader.GpuUniformCache uniforms = new com.iridium126.createmanaindustry.client.gpu.shader.GpuUniformCache();
    private static final EmitterSpec SPEC=com.iridium126.createmanaindustry.client.greattrick.GreatTrickParticleSpecs.conjure();
    private int input,jobs,capacity,prepare,reserve,emit;
    private int previousJobs;
    private final Map<PartitionClient.Field,Integer> committedFields=new IdentityHashMap<>();
    private long committedGeneration=-1,candidateGeneration;
    private boolean staged;
    private static final int PULSE_FACES = 128;
    private static final int PULSE_FACE_BYTES = 64;
    private ByteBuffer staging;
    private ByteBuffer pulses;
    private List<PartitionClient.Field> fields=List.of();
    private final Map<UUID,Vec3> frozen=new HashMap<>();
    private boolean disabled;
    public boolean prepare(Vec3 camera) {
        staged=false;
        if(disabled||ClientConfig.partitionMaxParticles<=0)return false;
        try {
            fields=PartitionClient.frames(camera,ClientConfig.particleFadeDistance).stream().limit(2048).toList();
            frozen.keySet().retainAll(fields.stream().map(f->f.id).collect(java.util.stream.Collectors.toSet()));
            if(fields.isEmpty())return false;
            if(prepare==0){prepare=compile("partition_prepare.comp");reserve=compile("partition_reserve.comp");emit=compile("partition_emit.comp");}
            if(fields.size()>capacity) {
                int oldCapacity=capacity;
                capacity=Integer.highestOneBit(fields.size())*2;
                if(input!=0){com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(input);com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(jobs);}
                if (pulses == null) pulses = BufferUtils.createByteBuffer(PULSE_FACES * PULSE_FACE_BYTES);
                input=buffer((long)capacity*64 + pulses.capacity());jobs=buffer((long)capacity*18*64);staging=BufferUtils.createByteBuffer(capacity*64);
                int next=buffer((long)capacity*18*64);
                if(previousJobs!=0){com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.copyNamedBufferSubData(previousJobs,next,0,0,(long)oldCapacity*18*64);com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(previousJobs);}
                previousJobs=next;
            }
            staging.clear();
            pulses.clear();
            float time=PartitionClient.now();
            for(var f:fields) {
                var b=f.bounds;
                int pulseBase = fields.size() * 4 + pulses.position() / 16;
                int pulseMask = 0;
                for (int face = 0; face < 6 && pulses.remaining() >= PULSE_FACE_BYTES; face++) {
                    var first = f.pulse(face * 2, time);
                    var second = f.pulse(face * 2 + 1, time);
                    if (first == null && second == null) continue;
                    pulseMask |= 1 << face;
                    putPulse(first, time, camera);
                    putPulse(second, time, camera);
                }
                staging.putFloat((float)(b.minX()-camera.x)).putFloat((float)(b.minY()-camera.y)).putFloat((float)(b.minZ()-camera.z)).putInt(pulseBase);
                staging.putFloat((float)(b.high(0)-camera.x)).putFloat((float)(b.high(1)-camera.y)).putFloat((float)(b.high(2)-camera.z)).putInt(pulseMask);
                staging.putFloat(time-f.born).putFloat(f.stopped<0?-1:time-f.stopped).putFloat(f.animate?1:0).putFloat(f.id.hashCode()&65535);
                Vec3 anchor=f.stopped<0?Vec3.ZERO:frozen.computeIfAbsent(f.id,k->camera).subtract(camera);
                staging.putFloat((float)anchor.x).putFloat((float)anchor.y).putFloat((float)anchor.z).putInt(committedFields.getOrDefault(f,-1)+1);
            }
            staging.flip();
            pulses.flip();
            GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,input);
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER,0,staging);
            if (pulses.hasRemaining())
                com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER, fields.size()*64, pulses);
            return true;
        }catch(RuntimeException error){close();disabled=true;com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.error(CMILog.TRICKSTER + "Partition GPU rendering disabled until reload",error);return false;}
    }
    private void putPulse(PartitionClient.Pulse pulse, float time, Vec3 camera) {
        if (pulse == null) {
            pulses.putLong(0).putLong(0).putLong(0).putLong(0);
            return;
        }
        var point = pulse.point();
        var kind = pulse.kind();
        pulses.putFloat((float)(point.x-camera.x)).putFloat((float)(point.y-camera.y))
                .putFloat((float)(point.z-camera.z)).putFloat((time-pulse.start())/kind.duration);
        pulses.putFloat(kind.radius).putFloat(kind.intensity).putLong(0);
    }

    public void generate(ParticleAppendTarget output,int slot,org.joml.Matrix4fc view,org.joml.Matrix4fc projection,float[] frustum,float throttle) {
        if(fields.isEmpty())return;
        int emitter=output.ensureEmitter(SPEC);if(emitter<0)return;output.flushHeaders();
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,0,input);GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,1,jobs);
        output.bind(output.reserveOutput(),slot,4,5);
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(prepare);uint(prepare,"uCount",fields.size());scalar(prepare,"uFadeDistance",ClientConfig.particleFadeDistance);
        GL20.glUniform4fv(uniforms.location(prepare,"uFrustum"),frustum);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute((fields.size()*18+63)/64,1,1);barrier();
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(reserve);uint(reserve,"uCount",fields.size());uint(reserve,"uCapacity",output.capacity());
        uint(reserve,"uBudget",(int)(ClientConfig.partitionMaxParticles*Math.max(0,Math.min(1,throttle))));
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute(1,1,1);barrier();
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(emit);uint(emit,"uEmitter",emitter);scalar(emit,"uFadeDistance",ClientConfig.particleFadeDistance);
        output.bindHistory(emit);GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,6,previousJobs);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1i(uniforms.location(emit,"uHistoryConsecutive"),committedGeneration>=0&&committedGeneration+1==output.historyGeneration()?1:0);
        uniforms.matrix(emit,"uView",view);
        uniforms.matrix(emit,"uProjection",projection);
        scalar(emit,"uViewportHeight",net.minecraft.client.Minecraft.getInstance().getWindow().getHeight());
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute(fields.size()*18,1,1);barrier();
        candidateGeneration=output.historyGeneration();staged=true;
    }
    private static int compile(String path){return com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler.compute(path,"#version 450 core\n"+SOURCES.apply(path));}
    private static void barrier(){com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);}
    private void uint(int p,String n,int v){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(uniforms.location(p,n),v);}
    private void scalar(int p,String n,float v){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(uniforms.location(p,n),v);}
    private static int buffer(long size){int b=GL15.glGenBuffers();GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,b);com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.allocate(GL43.GL_SHADER_STORAGE_BUFFER,size,GL15.GL_DYNAMIC_COPY);return b;}
    public void commit(){if(!staged)return;staged=false;int old=previousJobs;previousJobs=jobs;jobs=old;committedFields.clear();for(int i=0;i<fields.size();i++)committedFields.put(fields.get(i),i);committedGeneration=candidateGeneration;}
    public void reset(){staged=false;committedGeneration=-1;committedFields.clear();fields=List.of();frozen.clear();}
    public void close(){uniforms.clear();for(int b:new int[]{input,jobs,previousJobs})if(b!=0)com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(b);for(int p:new int[]{prepare,reserve,emit})if(p!=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(p);input=jobs=previousJobs=prepare=reserve=emit=capacity=0;staging=pulses=null;disabled=false;reset();}
}
