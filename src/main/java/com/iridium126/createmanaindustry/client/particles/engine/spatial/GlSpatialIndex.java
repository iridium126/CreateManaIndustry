package com.iridium126.createmanaindustry.client.particles.engine.spatial;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;

import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.shader.*;
import com.iridium126.createmanaindustry.client.particles.engine.ParticlePrograms;
import com.iridium126.createmanaindustry.client.particles.engine.StormComputePrograms;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;

/** Portable Morton LBVH. The same descriptor and probe directions are used by OptiX. */
public final class GlSpatialIndex implements AutoCloseable {
    // Keep the sorted leaf permutation for at most three consecutive motion updates.
    private static final int REBUILD_INTERVAL=4;
    private int topologyAge,lastMembers,lastTerrain;
    private long lastEpoch,lastScene,lastTick;
    private int program;
    private final int capacity,terrainCapacity,n,groups;
    private final int[] keys=new int[2];
    private int nodes,histogram,offsets;
    public GlSpatialIndex(int capacity,int terrainCapacity){
        this(capacity,terrainCapacity,null);
    }
    public GlSpatialIndex(int capacity,int terrainCapacity,String source){
        this.capacity=capacity;this.terrainCapacity=terrainCapacity;n=capacity+terrainCapacity;groups=(n+255)/256;
        try{program=source==null?StormComputePrograms.BVH.acquire():GpuShaderCompiler.compute("GL spatial LBVH","#version 450 core\n"+ParticlePrograms.commonPrelude()+source);
        keys[0]=buffer(n*8L);keys[1]=buffer(n*8L);nodes=buffer((2L*n-1)*48);histogram=buffer(groups*256L*4);offsets=buffer(groups*256L*4);
        }catch(RuntimeException|LinkageError failure){close();throw failure;}
    }
    private static int buffer(long bytes){int b=GL45.glCreateBuffers();GL45.glNamedBufferData(b,bytes,GL15.GL_DYNAMIC_COPY);if(GL45.glGetNamedBufferParameteri64(b,GL15.GL_BUFFER_SIZE)!=bytes){GpuBufferNames.delete(b);throw new IllegalStateException("GL index allocation failed");}return b;}
    private static void bind(int at,int buffer){GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,at,buffer);}
    private void ui(String name,int n){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(program,GpuUniforms.loc(program,name),n);}
    private void pair(String name,long n){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform2ui(program,GpuUniforms.loc(program,name),(int)n,(int)(n>>>32));}
    private void phase(int n,int groups){ui("phase",n);GpuReplayCommands.dispatchCompute(Math.max(1,groups),1,1);GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT|(n==8?GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT|GL42.GL_TEXTURE_FETCH_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT:0));}
    public void query(int input,int output,long nonce,long epoch,long sourceTick,long scene,int probes,int kind,float x,float y,float z){
        query(input,output,nonce,epoch,sourceTick,scene,probes,kind,x,y,z,capacity,terrainCapacity,false);
    }
    public void invalidateTopology(){topologyAge=0;}
    public void queryRange(int input,int output,long nonce,long epoch,long sourceTick,long scene,int probes,int kind,float x,float y,float z,int members,int terrain){
        if(members<0||members>capacity||terrain<0||terrain>terrainCapacity)throw new IllegalArgumentException("Spatial range exceeds capacity");
        query(input,output,nonce,epoch,sourceTick,scene,probes,kind,x,y,z,members,terrain,true);
    }
    private void query(int input,int output,long nonce,long epoch,long sourceTick,long scene,int probes,int kind,float x,float y,float z,int members,int terrain,boolean ranged){
        int active=Math.max(1,members+terrain),activeGroups=(active+255)/256;
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(program);bind(0,input);bind(1,output);bind(2,keys[0]);bind(3,keys[1]);bind(4,nodes);bind(5,histogram);bind(6,offsets);
        com.iridium126.createmanaindustry.client.allaystorm.StormCollisionRuntime.bindCurrent(program);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(program,GpuUniforms.loc(program,"ranged"),ranged?1:0);ui("memberCount",members);ui("terrainCount",terrain);
        ui("capacity",capacity);ui("terrainCapacity",terrainCapacity);ui("probes",probes);ui("kind",kind);ui("nodeBudget",256);
        pair("nonce",nonce);pair("epoch",epoch);pair("sourceTick",sourceTick);pair("scene",scene);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform3f(program,GpuUniforms.loc(program,"anchor"),x,y,z);
        boolean motion=ranged&&kind==0&&members>0;
        boolean refit=motion&&topologyAge>0&&topologyAge<REBUILD_INTERVAL
                &&members==lastMembers&&terrain==lastTerrain&&epoch==lastEpoch
                &&scene==lastScene&&sourceTick==lastTick+1;
        int age=refit?topologyAge+1:1;
        invalidateTopology();
        if(refit){
            phase(10,1); // Publish and validate the header before any row reports an error.
            phase(9,activeGroups);
        }else{
            phase(0,(2*active+254)/256);
            phase(1,activeGroups);
            for(int pass=0;pass<4;pass++){
                bind(2,keys[pass&1]);bind(3,keys[(pass&1)^1]);
                ui("shift",pass*8);
                phase(2,activeGroups);phase(3,1);phase(4,activeGroups);
            }
            bind(2,keys[0]);
            phase(5,activeGroups);
        }
        phase(6,activeGroups);phase(7,(members+255)/256);phase(8,1);
        if(motion){
            lastMembers=members;lastTerrain=terrain;lastEpoch=epoch;lastScene=scene;lastTick=sourceTick;
            topologyAge=age;
        }
    }
    @Override public void close(){for(int b:keys)GpuBufferNames.delete(b);for(int b:new int[]{nodes,histogram,offsets})GpuBufferNames.delete(b);GpuPrograms.delete(program);}
}
