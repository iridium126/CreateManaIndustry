package com.iridium126.createmanaindustry.client.packages.render;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.packages.authority.PackageGpuIdentityReservations;
import com.iridium126.createmanaindustry.client.packages.simulation.PackageChainFramesGpu;
import com.iridium126.createmanaindustry.client.packages.world.PackageCollisionCache;
import com.iridium126.createmanaindustry.client.packages.world.PackageLightGpu;

import com.iridium126.createmanaindustry.client.packages.feedback.PackageCpuDiagnostics;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageLightFeedbackGpu;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageLightRequests;

import com.iridium126.createmanaindustry.client.gpu.GpuCapabilities;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryStack;

/**
 * Imports GPU package poses into the engine's ordinary 64-byte pool, then groups box and
 * rig instances on the GPU. Admission/commands/attachments use the same commit boundary
 * as the pool. No GPU counts are read by the CPU and no particle index is a network identity.
 */
public final class PackagePoolGpu implements AutoCloseable {
    public static final int META_BYTES=80, VERTEX_BYTES=48, MESH_BYTES=16;
    public static final int NO_MESH=-1, CHAIN=1, FLIPPED=2, HIDDEN=4, FRAMED=8, ACTIVE_AUTHORITY=16;
    public static final int ATTACHMENT_BYTES=176;
    public enum DrawPass { GBUFFER, SHADOW }
    private static final class PassState {int commands,instances,pool;long publication=-1;}
    private final PassState[] drawPasses=new PassState[DrawPass.values().length];
    private final int[] publishedPools=new int[2];
    private long publication;
    private final int[] passTextures=new int[3],passTextureBuffers=new int[3];
    private final int textureUnits,textureTexels;
    private boolean sampledLightingEnabled;
    private long displayPublication=-1,sampledPublication=-1;
    private int sampledPool;
    private float sampledPartial,sampledChainPartial;
    void beginDisplay(long publication){displayPublication=publication;}
    private static final String[] COMPUTE={"pool_select","pool_reserve","pool_import","draw_count","draw_prefix","draw_scatter"};
    private final int capacity, packageCapacity, maxMeshes;
    private final boolean supportsFusedImport;
    private boolean fusedImportCount;
    private final int[] programs=new int[13], admission=new int[2], commands=new int[2], instances=new int[2], attachments=new int[2], nativeBounds=new int[2];
    private static final String[] UNIFORMS={"uCount","uCapacity","uBodyCount","uMeshCount","uEmitter","uOrigin","uCamPos","uFrustum","ModelViewMat","ProjMat","uPartialTick","uLightingMode","uConstantAmbient","uLight0","uLight1","uLightTableSize","uLightDataOffset","uSampledLighting","uFeedback","uFrustumCount","uCullBounds","uFrameCount","uEntityViewScale","uNativeCull","uChainPartialTick","uSeparateChainInterpolation","uMainRangeSquared","uPrepareBasicDraw"};
    private final int[][] locations=new int[13][UNIFORMS.length];
    private final int[] uniformCounts=new int[13],uniformBodyCounts=new int[13],uniformFrameCounts=new int[13];
    private int sampledLight;
    private PackageLightGpu lightSource;
    private PackageLightFeedbackGpu lightFeedback;
    private long lightEpoch;
    private int metadata, selection, reservation, meshes, cursors, vertices, vertexAttributes, vao;
    private int chainVisibility,drawVisibility;
    private final java.nio.IntBuffer chainVisibilityUpload;
    private final int[] cachedChainVisibility;
    private boolean chainVisibilityUploaded;
    private int count, meshCount, committed=-1, staged=-1, stagedCount;
    private final int[] candidateCounts=new int[2];
    private final boolean[] basicDrawReady=new boolean[2];
    private boolean closed;
    private int bodyBuffer,chainBuffer,historyBuffer,bodyCount,frameBuffer,frameCount;
    private PackageChainFramesGpu.View frameView;
    private record Identity(long id,long generation) {}
    private final PackageGpuIdentityReservations identities=new PackageGpuIdentityReservations();
    private Set<Integer> bodyIndices=new HashSet<>();
    private final byte[] candidateFlags;
    private final int[] candidateBodies;
    private final java.util.TreeSet<Integer> reusable=new java.util.TreeSet<>();
    private double originX,originY,originZ;
    private float chainPartial=Float.NaN;
    private float viewScale=1;
    private float mainRangeSquared=-1;
    /** Main-camera range shared with the particle engine; shadows retain their native policy. */
    public void mainRenderDistance(float distance) {
        if(!Float.isFinite(distance) || distance<=0 || !Float.isFinite(distance*distance))
            throw new IllegalArgumentException("Package main render distance");
        mainRangeSquared=distance*distance;
    }
    /** Supplied by the game renderer; GPU validation needs no entity/registry bootstrap. */
    public void viewScale(float scale){if(!Float.isFinite(scale)||scale<=0)throw new IllegalArgumentException("Package view scale");viewScale=scale;}
    public void chainInterpolation(float partial){chainPartial=partial;}
    public float chainInterpolationOr(float partial){return Math.clamp(Float.isFinite(chainPartial)?chainPartial:partial,0,1);}

    public PackagePoolGpu(int capacity,int maxMeshes,Function<String,String> sources) {
        if(capacity<=0 || maxMeshes<=0 || maxMeshes>4096)throw new IllegalArgumentException("Package pool limits");
        supportsFusedImport=GpuCapabilities.current().computeStorageBlocks()>=14;
        this.capacity=capacity;this.packageCapacity=Math.min(capacity,131072);this.maxMeshes=maxMeshes;
        chainVisibilityUpload=BufferUtils.createIntBuffer((packageCapacity+31)/32);
        cachedChainVisibility=new int[(packageCapacity+31)/32];
        textureUnits=GpuCapabilities.current().textureUnits();textureTexels=GpuCapabilities.current().textureBufferTexels();
        candidateFlags=new byte[packageCapacity];candidateBodies=new int[packageCapacity];java.util.Arrays.fill(candidateBodies,-1);
        if((packageCapacity+63L)/64>GpuCapabilities.current().computeGroupsX()
                || (long)packageCapacity*ATTACHMENT_BYTES>GpuCapabilities.current().storageBlockBytes())
            throw new IllegalArgumentException("Package attachment exceeds device limits");
        try {
            rebuild(sources);
            metadata=buffer((long)packageCapacity*META_BYTES);selection=buffer(16L+4L*packageCapacity);reservation=buffer(16);
            meshes=buffer((long)maxMeshes*MESH_BYTES);cursors=buffer((long)maxMeshes*8);vertices=buffer(VERTEX_BYTES);
            chainVisibility=buffer((long)Math.max(1,(packageCapacity+31)/32)*4);
            drawVisibility=buffer((long)packageCapacity*4);
            sampledLight=buffer((long)packageCapacity*4);clear(sampledLight);
            for(int j=0;j<2;j++) {
                admission[j]=buffer((long)packageCapacity*32);commands[j]=buffer((long)maxMeshes*16);
                instances[j]=buffer((long)packageCapacity*16);attachments[j]=buffer((long)packageCapacity*ATTACHMENT_BYTES);
                nativeBounds[j]=buffer((long)packageCapacity*16);
            }
            vao=GL30.glGenVertexArrays();GL30.glBindVertexArray(vao);
            GpuBindings.bind(GL15.GL_ARRAY_BUFFER,vertices);
            int[] sizes={3,2,3,4};int offset=0;
            for(int j=0;j<4;j++) {
                GL20.glEnableVertexAttribArray(j);GL20.glVertexAttribPointer(j,sizes[j],GL11.GL_FLOAT,false,VERTEX_BYTES,offset);
                offset+=sizes[j]*4;
            }
            GL20.glEnableVertexAttribArray(4);GL33.glVertexAttribDivisor(4,1);
            vertexAttributes=buffer(PackageMeshAttributes.BYTES);
            GpuBindings.bind(GL15.GL_ARRAY_BUFFER,vertexAttributes);
            for(int j=5;j<8;j++) {
                GL20.glEnableVertexAttribArray(j);
                GL20.glVertexAttribPointer(j,j==5?3:j==6?4:2,GL11.GL_FLOAT,false,PackageMeshAttributes.BYTES,j==5?0:j==6?12:28);
            }
            GL30.glBindVertexArray(0);
        } catch(RuntimeException failure) {close();throw failure;}
    }
    /** Compile every candidate before replacing any live program. Failure leaves current programs usable. */
    public void rebuild(Function<String,String> sources) {
        ensureOpen();int[] candidate=new int[programs.length];int[][] uniform=new int[programs.length][UNIFORMS.length];
        try {
            for(int p=0;p<COMPUTE.length;p++) {
                String define=p==2 && supportsFusedImport?"#define CMI_IMPORT_DRAW\n":"";
                if(p==5 && supportsFusedImport && GL20.glGetUniformLocation(candidate[2],"uPrepareBasicDraw")>=0)
                    define="#define CMI_IMPORTED_SCATTER\n";
                candidate[p]=link(define+sources.apply("packages/"+COMPUTE[p]+".comp"),null);
            }
            candidate[6]=link(sources.apply("packages/package.vsh"),sources.apply("packages/package.fsh"));
            candidate[7]=link(sources.apply("packages/light_sample.comp"),null);
            candidate[8]=link(sources.apply("packages/light_requests.comp"),null);
            for(int p=9;p<12;p++)candidate[p]=link("#define CMI_SPLIT_DRAW\n"+sources.apply("packages/"+COMPUTE[p-6]+".comp"),null);
            // A separate import-only program avoids the fused kernel's register footprint in Iris.
            candidate[12]=link(sources.apply("packages/pool_import.comp"),null);
            for(int p=0;p<candidate.length;p++)for(int j=0;j<UNIFORMS.length;j++)
                uniform[p][j]=GL20.glGetUniformLocation(candidate[p],UNIFORMS[j]);
            for(int p=0;p<candidate.length;p++) {
                if(uniform[p][1]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(candidate[p],uniform[p][1],capacity);
                if(uniform[p][3]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(candidate[p],uniform[p][3],meshCount);
            }
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(candidate[6],GL20.glGetUniformLocation(candidate[6],"uAtlas"),1);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(candidate[6],GL20.glGetUniformLocation(candidate[6],"uLightmap"),2);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform3f(candidate[6],uniform[6][13],.16169f,.80845f,-.56594f);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform3f(candidate[6],uniform[6][14],-.16169f,.80845f,.56594f);
        } catch(RuntimeException failure) {for(int p:candidate)if(p!=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(p);throw failure;}
        fusedImportCount=uniform[2][27]>=0;
        for(int p=0;p<programs.length;p++) {
            if(programs[p]!=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(programs[p]);programs[p]=candidate[p];
            System.arraycopy(uniform[p],0,locations[p],0,UNIFORMS.length);
            uniformCounts[p]=uniformBodyCounts[p]=uniformFrameCounts[p]=-1;
        }
    }
    private static int buffer(long bytes) {
        int b=GL15.glGenBuffers();GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,b);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.allocate(GL43.GL_SHADER_STORAGE_BUFFER,bytes,GL15.GL_DYNAMIC_DRAW);return b;
    }
    private static int link(String primary,String fragment) {
        if(primary==null||primary.isBlank())throw new IllegalArgumentException("Missing package shader");
        return fragment==null?com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler.compute("PackagePoolGpu", "#version 450 core\n"+primary)
                :com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler.graphics("PackagePoolGpu", "#version 450 core\n"+primary,"#version 450 core\n"+fragment);
    }

    /** Mutation-time upload; callers reuse staging storage. Stable identities and body indices must be unique. */
    public void uploadMetadata(ByteBuffer data,int count) {
        ensureOpen();
        if(count<0 || count>packageCapacity || !data.isDirect() || data.remaining()!=count*META_BYTES)
            throw new IllegalArgumentException("Package metadata layout");
        Set<Identity> nextIdentities=new HashSet<>();Set<Integer> nextBodies=new HashSet<>();
        validateMetadata(data,count,nextIdentities,nextBodies);
        upload(metadata,data);this.count=count;reusable.clear();
        // Full replacement can recycle candidate indices for different stable identities.
        // Append/visibility changes keep the existing lifetime's confirmed light instead.
        clear(sampledLight);
        ByteBuffer flags=data.duplicate().order(ByteOrder.nativeOrder());
        for(int i=0;i<count;i++){candidateFlags[i]=(byte)flags.getInt(flags.position()+i*META_BYTES+28);candidateBodies[i]=flags.getInt(flags.position()+i*META_BYTES+16);}
        identities.clear();reserveIdentities(data,count,0);bodyIndices=nextBodies;
    }
    /** Adds stable package identities without retransmitting or revalidating the existing population. */
    public void appendMetadata(ByteBuffer data,int added) {
        ensureOpen();
        if(added<0 || added>packageCapacity-count || !data.isDirect() || data.remaining()!=added*META_BYTES)
            throw new IllegalArgumentException("Package metadata append layout/capacity");
        Set<Identity> newIdentities=new HashSet<>();Set<Integer> newBodies=new HashSet<>();
        validateMetadata(data,added,newIdentities,newBodies);
        for(Identity identity:newIdentities)if(identities.contains(identity.id,identity.generation))
            throw new IllegalArgumentException("Duplicate existing package identity");
        for(int body:newBodies)if(bodyIndices.contains(body))
            throw new IllegalArgumentException("Duplicate existing package body");
        if(added==0)return;
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,metadata);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER,(long)count*META_BYTES,data);
        ByteBuffer flags=data.duplicate().order(ByteOrder.nativeOrder());
        for(int i=0;i<added;i++){candidateFlags[count+i]=(byte)flags.getInt(flags.position()+i*META_BYTES+28);candidateBodies[count+i]=flags.getInt(flags.position()+i*META_BYTES+16);}
        reserveIdentities(data,added,count);count+=added;bodyIndices.addAll(newBodies);
    }
    public int availableCandidates(){ensureOpen();return packageCapacity-count+reusable.size();}
    public int nextCandidate(){ensureOpen();return reusable.isEmpty()?(count<packageCapacity?count:-1):reusable.first();}
    /** Exact retirement confirmation and external reference drainage are prerequisites. */
    public void makeReusable(int candidate){
        ensureOpen();if(staged>=0||candidate<0||candidate>=count||!identities.retired(candidate))throw new IllegalArgumentException("Pool recycle fence");
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT|GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        bodyIndices.remove(candidateBodies[candidate]);candidateBodies[candidate]=-1;identities.reclaim(candidate);reusable.add(candidate);
        for(int buffer:new int[]{sampledLight,admission[0],admission[1],attachments[0],attachments[1],nativeBounds[0],nativeBounds[1]}){
            int stride=buffer==sampledLight?4:(buffer==admission[0]||buffer==admission[1]?32:ATTACHMENT_BYTES);
            if(buffer==nativeBounds[0] || buffer==nativeBounds[1])stride=16;
            GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,buffer);
            try(var stack=MemoryStack.stackPush()){com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.clearBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER,GL30.GL_R32UI,(long)candidate*stride,stride,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,stack.ints(0));}
        }
        while(count>0&&reusable.remove(count-1))count--;
    }
    public void writeMetadata(int candidate,ByteBuffer data){
        ensureOpen();if(candidate==count){appendMetadata(data,1);return;}
        if(!reusable.contains(candidate)||data.remaining()!=META_BYTES)throw new IllegalArgumentException("Pool replacement is not recyclable");
        var nextIdentities=new HashSet<Identity>();var nextBodies=new HashSet<Integer>();validateMetadata(data,1,nextIdentities,nextBodies);
        var v=data.duplicate().order(ByteOrder.nativeOrder());long id=v.getLong(v.position()),generation=v.getLong(v.position()+8);int body=v.getInt(v.position()+16);
        if(identities.contains(id,generation)||bodyIndices.contains(body)||(v.getInt(v.position()+28)&HIDDEN)==0)throw new IllegalArgumentException("Pool replacement identity/body");
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,metadata);com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER,(long)candidate*META_BYTES,data);
        identities.reserve(id,generation,candidate);candidateBodies[candidate]=body;bodyIndices.add(body);candidateFlags[candidate]=(byte)v.getInt(v.position()+28);reusable.remove(candidate);
    }
    private void reserveIdentities(ByteBuffer data,int length,int first) {
        var v=data.duplicate().order(ByteOrder.nativeOrder());
        for(int i=0;i<length;i++){int p=v.position()+i*META_BYTES;identities.reserve(v.getLong(p),v.getLong(p+8),first+i);}
    }
    public boolean reservesIdentity(long id,long generation){ensureOpen();return identities.contains(id,generation);}
    /** Call only after the exact retired candidate is absent from a confirmed pool commit. */
    public void retireIdentity(int candidate,long id,long generation) {
        ensureOpen();
        if(candidate<0 || candidate>=count || staged>=0 || (candidateFlags[candidate]&HIDDEN)==0
                || (candidateFlags[candidate]&ACTIVE_AUTHORITY)!=0)throw new IllegalArgumentException("Package identity still visible or staged");
        identities.retire(id,generation,candidate);
    }
    /** A prepared candidate reserves a real slot while Create still owns and renders it. */
    public void setHidden(int candidate,boolean hidden) {
        ensureOpen();
        if(candidate<0 || candidate>=count || staged>=0 || !hidden && identities.retired(candidate))throw new IllegalArgumentException("Package visibility transition outside live committed generation");
        int previous=Byte.toUnsignedInt(candidateFlags[candidate]);
        int next=hidden?previous|HIDDEN:previous&~HIDDEN;
        if(next==previous)return;
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,metadata);
        try(MemoryStack stack=MemoryStack.stackPush()) {
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER,(long)candidate*META_BYTES+28,stack.ints(next));
        }
        candidateFlags[candidate]=(byte)next;
    }
    /** Mark a visibly admitted free package as carrying simulation authority. */
    public void setAuthorityActive(int candidate,boolean active) {
        ensureOpen();
        if(candidate<0 || candidate>=count || staged>=0 || active && identities.retired(candidate))throw new IllegalArgumentException("Package authority transition outside live committed generation");
        int previous=Byte.toUnsignedInt(candidateFlags[candidate]);
        int next=active?previous|ACTIVE_AUTHORITY:previous&~ACTIVE_AUTHORITY;
        if(next==previous)return;
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,metadata);
        try(MemoryStack stack=MemoryStack.stackPush()) {
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER,(long)candidate*META_BYTES+28,stack.ints(next));
        }
        candidateFlags[candidate]=(byte)next;
    }
    private static void validateMetadata(ByteBuffer data,int count,Set<Identity> identities,Set<Integer> bodies) {
        ByteBuffer v=data.duplicate().order(ByteOrder.nativeOrder());
        for(int i=0;i<count;i++) {
            int p=v.position()+i*META_BYTES;
            long id=v.getLong(p),generation=v.getLong(p+8);
            int body=v.getInt(p+16);
            if(id<=0 || generation<=0 || body<0 || !identities.add(new Identity(id,generation)) || !bodies.add(body))
                throw new IllegalArgumentException("Invalid/duplicate package identity or body");
            int flags=v.getInt(p+28);if((flags&~(CHAIN|FLIPPED|HIDDEN|FRAMED|ACTIVE_AUTHORITY))!=0 || (flags&FRAMED)!=0&&(flags&CHAIN)==0)throw new IllegalArgumentException("Package flags");
            for(int j=0;j<12;j++)if(j!=7 && !Float.isFinite(v.getFloat(p+32+j*4)))
                throw new IllegalArgumentException("Non-finite package metadata");
        }
    }
    /** Geometry ranges are shared by all instances; replacing them requires a lifecycle/reload boundary. */
    public void uploadMeshes(ByteBuffer vertexData,ByteBuffer ranges,int meshCount) {
        uploadMeshes(vertexData,ranges,meshCount,PackageMeshAttributes.build(vertexData,ranges,meshCount,null));
    }
    public void uploadMeshes(ByteBuffer vertexData,ByteBuffer ranges,int meshCount,ByteBuffer attributes) {
        ensureOpen();
        if(meshCount<0 || meshCount>maxMeshes || !ranges.isDirect() || !vertexData.isDirect()
                || ranges.remaining()!=meshCount*MESH_BYTES || vertexData.remaining()%VERTEX_BYTES!=0)
            throw new IllegalArgumentException("Package mesh layout");
        int vertexCount=vertexData.remaining()/VERTEX_BYTES;
        if(!attributes.isDirect() || attributes.remaining()!=(long)vertexCount*PackageMeshAttributes.BYTES)
            throw new IllegalArgumentException("Package shaderpack attributes layout");
        ByteBuffer r=ranges.duplicate().order(ByteOrder.nativeOrder());
        for(int m=0;m<meshCount;m++) {
            int p=r.position()+m*MESH_BYTES,first=r.getInt(p),n=r.getInt(p+4);
            float radius=r.getFloat(p+8);
            if(first<0 || n<0 || n%3!=0 || (long)first+n>vertexCount || !Float.isFinite(radius) || radius<0)
                throw new IllegalArgumentException("Package mesh range");
        }
        upload(meshes,ranges);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuBindings.bind(GL15.GL_ARRAY_BUFFER,vertices);com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.allocate(GL15.GL_ARRAY_BUFFER,vertexData,GL15.GL_STATIC_DRAW);
        GpuBindings.bind(GL15.GL_ARRAY_BUFFER,vertexAttributes);com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.allocate(GL15.GL_ARRAY_BUFFER,attributes,GL15.GL_STATIC_DRAW);
        this.meshCount=meshCount;
        for(int p=0;p<programs.length;p++)if(locations[p][3]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(programs[p],locations[p][3],meshCount);
        invalidate();
    }
    private static void upload(int buffer,ByteBuffer bytes) {
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,buffer);com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER,0,bytes);
    }
    public void source(int bodyBuffer,int chainBuffer,int historyBuffer,int bodyCount,double x,double y,double z) {
        ensureOpen();
        if(bodyBuffer<=0 || chainBuffer<=0 || historyBuffer<=0 || bodyCount<0 || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
            throw new IllegalArgumentException("Package GPU source");
        this.bodyBuffer=bodyBuffer;this.chainBuffer=chainBuffer;this.historyBuffer=historyBuffer;this.bodyCount=bodyCount;
        originX=x;originY=y;originZ=z;
    }
    public boolean hasInput(){return !closed && count>0 && meshCount>0 && bodyBuffer>0;}
    public boolean needsStage(){return hasInput() || (!closed && committed>=0 && candidateCounts[committed]>0);}
    public int count(){return hasInput()?count:0;}
    public int metadataCount(){ensureOpen();return count;}
    /** Immutable identities/body indices; lifecycle flags may be newer than the draw bank.
     * Queries must also validate the committed admission identity/flags. */
    public int metadataBuffer(){ensureOpen();return metadata;}
    /** Candidate-indexed prefix plus optional parent extension from the committed generation. */
    public int attachmentBuffer(){ensureOpen();return committed<0?attachments[0]:attachments[committed];}
    /** Caller owns an immutable 96B/track source until the import has finished. No per-package
     * CPU matrices, count readback or extra render sampler. Missing frames reject admission. */
    public void chainFrames(int buffer,int count){
        ensureOpen();if(count<0||count>131072||count>0&&buffer<=0)throw new IllegalArgumentException("Chain frame source");
        sealFrames();
        frameBuffer=count==0?0:buffer;frameCount=count;
    }
    public void chainFrames(PackageChainFramesGpu.View view) {
        ensureOpen();java.util.Objects.requireNonNull(view);
        int buffer=view.buffer(),count=view.count();chainFrames(buffer,count);frameView=view;
    }
    private void sealFrames(){if(frameView!=null){var view=frameView;frameView=null;view.close();}}
    public boolean sourceMatches(int bodies,int chains,int history,int count,double x,double y,double z) {
        ensureOpen();return bodyBuffer==bodies && chainBuffer==chains && historyBuffer==history
                && bodyCount==count && originX==x && originY==y && originZ==z;
    }
    /** Called after ordinary update/emission. Uses the GPU counter, never the lagged CPU census. */
    public void stage(int pool,int counter,int emitter,float[] frustum,float cameraX,float cameraY,float cameraZ) {
        stage(pool,counter,emitter,frustum,cameraX,cameraY,cameraZ,true);
    }
    /** Iris consumes independently prepared commands; staging only publishes its input generation. */
    public void stage(int pool,int counter,int emitter,float[] frustum,float cameraX,float cameraY,float cameraZ,boolean prepareBasicDraw) {
        try{stagePrepared(pool,counter,emitter,frustum,cameraX,cameraY,cameraZ,prepareBasicDraw);}
        finally{sealFrames();}
    }
    private void stagePrepared(int pool,int counter,int emitter,float[] frustum,float cameraX,float cameraY,float cameraZ,boolean prepareBasicDraw) {
        ensureOpen();staged=committed<0?0:committed^1;
        stagedCount=emitter>=0?count():0;candidateCounts[staged]=stagedCount;
        publishedPools[staged]=pool;
        if(frustum.length!=24)throw new IllegalArgumentException("Frustum layout");
        basicDrawReady[staged]=prepareBasicDraw;
        if(prepareBasicDraw)clear(commands[staged]);
        clear(selection);
        try(MemoryStack stack=MemoryStack.stackPush()) {
            GpuBindings.bindBases(GL43.GL_SHADER_STORAGE_BUFFER,0,stack.ints(bodyBuffer,pool,metadata,counter,chainBuffer,
                    admission[staged],reservation,selection,attachments[staged],historyBuffer));
            GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,10,frameBuffer==0?metadata:frameBuffer);
        }
        use(0);dispatch(stagedCount);
        use(1);{PackageCpuDiagnostics.dispatch();com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute(1,1,1);}barrier();
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,3,nativeBounds[staged]);
        if(fusedImportCount && prepareBasicDraw) {
            try(var stack=MemoryStack.stackPush()) {
                GpuBindings.bindBases(GL43.GL_SHADER_STORAGE_BUFFER,11,stack.ints(commands[staged],meshes,drawVisibility));
            }
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(programs[2],locations[2][27],prepareBasicDraw?1:0);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform3f(programs[2],locations[2][6],cameraX,cameraY,cameraZ);
            GL41.glProgramUniform4fv(programs[2],locations[2][7],frustum);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1f(programs[2],locations[2][26],mainRangeSquared);
        }
        int importer=prepareBasicDraw?2:12;
        use(importer);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[importer][4],emitter);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current3f(locations[importer][5],
                ParticleSpace.staged().localX(originX),ParticleSpace.staged().localY(originY),ParticleSpace.staged().localZ(originZ));dispatch(stagedCount);
        if(!prepareBasicDraw)return;
        try(MemoryStack stack=MemoryStack.stackPush()) {
            GpuBindings.bindBases(GL43.GL_SHADER_STORAGE_BUFFER,0,stack.ints(pool,admission[staged],commands[staged],
                    instances[staged],cursors,meshes,attachments[staged]));
        }
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,9,drawVisibility);
        if(fusedImportCount) {
            GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,7,reservation);
            GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,8,selection);
        }
        for(int p=fusedImportCount?4:3;p<6;p++) {
            use(p);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current3f(locations[p][6],cameraX,cameraY,cameraZ);
            GL20.glUniform4fv(locations[p][7],frustum);
            if(locations[p][26]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(locations[p][26],mainRangeSquared);
            if(p==4){{PackageCpuDiagnostics.dispatch();com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute(1,1,1);}barrier();}else dispatch(stagedCount);
        }
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT|GL42.GL_COMMAND_BARRIER_BIT|GL42.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);
    }
    private void use(int p) {
        use(p,stagedCount);
    }
    private void use(int p,int count) {
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(programs[p]);
        if(locations[p][0]>=0 && uniformCounts[p]!=count){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[p][0],count);uniformCounts[p]=count;}
        if(locations[p][2]>=0 && uniformBodyCounts[p]!=bodyCount){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[p][2],bodyCount);uniformBodyCounts[p]=bodyCount;}
        if(locations[p][21]>=0 && uniformFrameCounts[p]!=frameCount){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[p][21],frameCount);uniformFrameCounts[p]=frameCount;}
    }
    private static void clear(int b) {
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,b);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.clearBufferData(GL43.GL_SHADER_STORAGE_BUFFER,GL30.GL_R32UI,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,(ByteBuffer)null);
    }
    private static void barrier(){com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);}
    private static void dispatch(int count){if(count>0){{PackageCpuDiagnostics.dispatch();com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute((count+63)/64,1,1);}barrier();}}
    public long validateCandidate(int pool) {
        ensureOpen();if(staged<0||publishedPools[staged]!=pool||publication==Long.MAX_VALUE)throw new IllegalStateException("Invalid package candidate");
        return publication+1;
    }
    public void commit(){ensureOpen();if(staged<0)throw new IllegalStateException("No package submission");long next=Math.incrementExact(publication);committed=staged;staged=-1;publication=next;}
    public void abort(){sealFrames();staged=-1;}
    public void invalidate(){displayPublication=sampledPublication=-1;committed=staged=-1;for(var pass:drawPasses)if(pass!=null)pass.publication=-1;}
    public void reset(){sealFrames();count=0;bodyBuffer=chainBuffer=historyBuffer=bodyCount=frameBuffer=frameCount=0;lightSource(null);clear(sampledLight);identities.clear();bodyIndices.clear();reusable.clear();java.util.Arrays.fill(candidateBodies,-1);invalidate();}
    public void lightSource(PackageLightGpu source){ensureOpen();if(lightSource==source)return;
        sampledPublication=-1;
        if(lightFeedback!=null)lightFeedback.close();lightFeedback=null;lightSource=null;clear(sampledLight);
        if(source!=null){long next=Math.incrementExact(lightEpoch);lightFeedback=new PackageLightFeedbackGpu(packageCapacity,next);lightEpoch=next;lightSource=source;}}
    public void pollLightRequests(java.util.function.Consumer<PackageCollisionCache.Section> consumer){ensureOpen();if(lightFeedback!=null)lightFeedback.poll(consumer);}
    public String lightFeedbackReport(){ensureOpen();return lightFeedback==null?"off":"readback="+lightFeedback.submittedBytes()+"B, pending="+lightFeedback.pending()
        +", skipped="+lightFeedback.skipped()+", overflow="+lightFeedback.overflow()+", latency="+lightFeedback.lastLatency()/1e6+"ms";}
    public int admissionBuffer(){ensureOpen();return committed<0?0:admission[committed];}
    public int admissionCount(){ensureOpen();return committed<0?0:candidateCounts[committed];}
    public int capacity(){ensureOpen();return capacity;}
    private void requireBasicDraw(){if(committed>=0 && !basicDrawReady[committed])throw new IllegalStateException("Basic package draw not prepared for this generation");}
    public int commandBuffer(){ensureOpen();requireBasicDraw();return committed<0?0:commands[committed];}
    public int instanceBuffer(){ensureOpen();requireBasicDraw();return committed<0?0:instances[committed];}
    public int committedPoolBuffer(){ensureOpen();return committed<0?0:publishedPools[committed];}
    public int packageCapacity(){ensureOpen();return packageCapacity;}
    /** GPU material split/cull of the exact committed generation. Native culling uses package
     * entity bounds for free packages and visible parent conveyors for chain packages.
     * Neither path imports, reserves, updates physics or publishes gameplay results. */
    public boolean preparePass(DrawPass kind,int pool,float[] frustum,float cameraX,float cameraY,float cameraZ) {
        return preparePass(kind,pool,frustum,6,-1,-1,cameraX,cameraY,cameraZ);
    }
    public boolean preparePass(DrawPass kind,int pool,float[] frustum,int planes,float distance,float safe,float cameraX,float cameraY,float cameraZ) {
        return preparePass(kind,pool,frustum,planes,distance,safe,cameraX,cameraY,cameraZ,null);
    }
    public boolean preparePass(DrawPass kind,int pool,float[] frustum,int planes,float distance,float safe,float cameraX,float cameraY,float cameraZ,int[] chainVisibility) {
        ensureOpen();java.util.Objects.requireNonNull(kind);
        if(frustum==null || planes<0 || planes>PackageDrawCulling.MAX_PLANES || frustum.length<planes*4 || frustum.length%4!=0
                || frustum.length>PackageDrawCulling.MAX_PLANES*4 || !Float.isFinite(distance) || !Float.isFinite(safe)
                || !Float.isFinite(cameraX) || !Float.isFinite(cameraY) || !Float.isFinite(cameraZ))
            throw new IllegalArgumentException("Package draw camera/frustum");
        for(float plane:frustum)if(!Float.isFinite(plane))throw new IllegalArgumentException("Nonfinite package draw frustum");
        if(committed<0 || meshCount==0)return false;
        if(pool!=publishedPools[committed])throw new IllegalArgumentException("Package draw uses another pool generation");
        var pass=drawPasses[kind.ordinal()];
        if(pass==null) {
            pass=new PassState();drawPasses[kind.ordinal()]=pass;
            pass.commands=buffer((long)maxMeshes*32);pass.instances=buffer((long)packageCapacity*16);
        }
        pass.publication=-1;
        clear(pass.commands);
        int words=(packageCapacity+31)/32;
        if(chainVisibility!=null && chainVisibility.length<words)throw new IllegalArgumentException("Package chain visibility mask capacity");
        boolean visibilityChanged=!chainVisibilityUploaded;
        if(!visibilityChanged && chainVisibility==null) {
            for(int i=0;i<words;i++)if(cachedChainVisibility[i]!=0){visibilityChanged=true;break;}
        } else if(!visibilityChanged) {
            visibilityChanged=!java.util.Arrays.equals(cachedChainVisibility,0,words,chainVisibility,0,words);
        }
        if(visibilityChanged) {
            chainVisibilityUpload.clear();
            if(chainVisibility==null) {
                for(int i=0;i<words;i++)chainVisibilityUpload.put(0);
                java.util.Arrays.fill(cachedChainVisibility,0);
            } else {
                chainVisibilityUpload.put(chainVisibility,0,words);
                System.arraycopy(chainVisibility,0,cachedChainVisibility,0,words);
            }
            chainVisibilityUpload.flip();
            GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER,this.chainVisibility);
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER,0,chainVisibilityUpload);
            chainVisibilityUploaded=true;
        }
        try(var stack=MemoryStack.stackPush()) {
            GpuBindings.bindBases(GL43.GL_SHADER_STORAGE_BUFFER,0,stack.ints(pool,admission[committed],pass.commands,pass.instances,cursors,meshes,attachments[committed]));
        }
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,7,nativeBounds[committed]);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,8,this.chainVisibility);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,9,drawVisibility);
        int count=candidateCounts[committed];
        for(int p=9;p<12;p++) {
            use(p,count);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current3f(locations[p][6],cameraX,cameraY,cameraZ);GL20.glUniform4fv(locations[p][7],frustum);
            if(locations[p][19]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[p][19],planes);
            if(locations[p][20]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current2f(locations[p][20],distance,safe);
            if(locations[p][22]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(locations[p][22],viewScale);
            if(locations[p][23]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[p][23],chainVisibility==null?0:1);
            if(locations[p][26]>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(locations[p][26],kind==DrawPass.GBUFFER?mainRangeSquared:-1);
            if(p==10){{PackageCpuDiagnostics.dispatch();com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute(1,1,1);}barrier();}else dispatch(count);
        }
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT|GL42.GL_COMMAND_BARRIER_BIT|GL42.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);
        pass.pool=pool;pass.publication=publication;return true;
    }
    private PassState prepared(DrawPass kind) {
        ensureOpen();java.util.Objects.requireNonNull(kind);var pass=drawPasses[kind.ordinal()];
        if(committed<0 || pass==null || pass.publication!=publication || pass.pool!=publishedPools[committed])
            throw new IllegalStateException("Package draw pass not prepared for committed generation");
        return pass;
    }
    public int passCommandBuffer(DrawPass kind){return prepared(kind).commands;}
    public int passInstanceBuffer(DrawPass kind){return prepared(kind).instances;}
    public int meshCount(){ensureOpen();return meshCount;}
    /** Three TBO views (RGBA32F pool, RGBA32F attachments, R32UI sampled light) let Iris's
     * injected vertex source avoid colliding with foreign SSBO bindings. Caller reserves the
     * sampler units and restores/unbinds them at its external boundary, then applies its shader. */
    public boolean bindPassTbos(DrawPass kind,int firstUnit,float partialTick) {
        var pass=prepared(kind);
        if(!Float.isFinite(partialTick) || firstUnit<0 || firstUnit>textureUnits-3 || (long)capacity*4>textureTexels || (long)packageCapacity*11>textureTexels)
            throw new IllegalArgumentException("Package TBO sampler/device capacity");
        sampleLight(pass.pool,partialTick);
        for(int i=0;i<3;i++) {
            int buffer=i==0?pass.pool:i==1?attachments[committed]:sampledLight;
            if(passTextures[i]==0)passTextures[i]=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            if(passTextureBuffers[i]!=buffer) {
                GL45.glTextureBuffer(passTextures[i],i==2?GL30.GL_R32UI:GL30.GL_RGBA32F,buffer);passTextureBuffers[i]=buffer;
            }
        }
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        try(var stack=MemoryStack.stackPush()){GL44.glBindTextures(firstUnit,stack.ints(passTextures));}
        return sampledLightingEnabled;
    }
    public void unbindPassTbos(int firstUnit) {
        ensureOpen();if(firstUnit<0 || firstUnit>textureUnits-3)throw new IllegalArgumentException("Package TBO sampler range");
        try(var stack=MemoryStack.stackPush()){GL44.glBindTextures(firstUnit,stack.ints(0,0,0));}
    }
    /** Caller owns the merged shader/texture/state boundary. Layer 0 is ground solid; 1 is
     * chain cutoutMipped (box and rig). Counts remain indirect, with no CPU census guard. */
    public void drawPreparedLayer(DrawPass kind,int layer) {
        if(layer<0 || layer>1)throw new IllegalArgumentException("Package material layer");
        drawPrepared(kind,layer,1,false);
    }
    /** Both layers can share one multi-draw when their program/state/IDs agree. */
    public void drawPrepared(DrawPass kind,int firstLayer,int layers,boolean tessellation) {
        if(firstLayer<0 || layers<1 || firstLayer+layers>2)throw new IllegalArgumentException("Package draw layer range");
        var pass=prepared(kind);GL30.glBindVertexArray(vao);GpuBindings.bind(GL15.GL_ARRAY_BUFFER,pass.instances);
        GL30.glVertexAttribIPointer(4,2,GL11.GL_UNSIGNED_INT,8,0L);
        GpuBindings.bind(GL40.GL_DRAW_INDIRECT_BUFFER,pass.commands);
        com.iridium126.createmanaindustry.client.particles.engine.ParticleDiagnostics.INSTANCE.drawCall();
        GL43.glMultiDrawArraysIndirect(tessellation?GL40.GL_PATCHES:GL11.GL_TRIANGLES,(long)firstLayer*meshCount*16,meshCount*layers,16);
    }
    public void lighting(boolean flywheel,boolean constantAmbient,Vector3fc light0,Vector3fc light1) {
        ensureOpen();
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(programs[6],locations[6][11],flywheel?1:0);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(programs[6],locations[6][12],constantAmbient?1:0);
        float a=light0.length(),b=light1.length();
        if(!(a>0 && b>0) || !Float.isFinite(a) || !Float.isFinite(b))return;
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform3f(programs[6],locations[6][13],light0.x()/a,light0.y()/a,light0.z()/a);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform3f(programs[6],locations[6][14],light1.x()/b,light1.y()/b,light1.z()/b);
    }
    public void draw(int pool,Matrix4fc view,Matrix4fc projection,float x,float y,float z,float partialTick) {
        ensureOpen();if(committed<0 || meshCount==0)return;
        // A shaderpack can be disabled between staging and AFTER_LEVEL. The next
        // frame builds basic commands; this boundary must never draw an older bank.
        if(!basicDrawReady[committed])return;
        if(pool!=publishedPools[committed])throw new IllegalArgumentException("Basic package draw uses another pool generation");
        sampleLight(pool,partialTick);
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(programs[6]);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,0,pool);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,6,attachments[committed]);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER,7,sampledLight);
        try(MemoryStack stack=MemoryStack.stackPush()) {
            GL20.glUniformMatrix4fv(locations[6][8],false,view.get(stack.mallocFloat(16)));
            GL20.glUniformMatrix4fv(locations[6][9],false,projection.get(stack.mallocFloat(16)));
        }
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current3f(locations[6][6],x,y,z);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(locations[6][10],Math.clamp(partialTick,0,1));
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(locations[6][24],chainInterpolationOr(partialTick));com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1i(locations[6][25],1);
        GL30.glBindVertexArray(vao);GpuBindings.bind(GL15.GL_ARRAY_BUFFER,instances[committed]);
        GL30.glVertexAttribIPointer(4,2,GL11.GL_UNSIGNED_INT,8,0L);
        GpuBindings.bind(GL40.GL_DRAW_INDIRECT_BUFFER,commands[committed]);
        com.iridium126.createmanaindustry.client.particles.engine.ParticleDiagnostics.INSTANCE.drawCall();
        GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES,0L,meshCount,16);
    }
    /** One lighting sample for all passes reading the same frozen positions. */
    private void sampleLight(int pool,float partialTick) {
        float partial=Math.clamp(partialTick,0,1),chain=chainInterpolationOr(partial);
        if(displayPublication>=0&&sampledPublication==displayPublication&&sampledPool==pool
                &&sampledPartial==partial&&sampledChainPartial==chain)return;
        try(var light=lightSource==null?null:lightSource.view()) {
            sampledLightingEnabled=light!=null;
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(programs[6],locations[6][17],light==null?0:1);
            if(light==null || candidateCounts[committed]==0)return;
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
            use(7,candidateCounts[committed]);
            var space=ParticleSpace.current();
            GL41.glProgramUniform3i(programs[7],locations[7][5],space.x(),space.y(),space.z());
            try(MemoryStack stack=MemoryStack.stackPush()) {
                GpuBindings.bindBases(GL43.GL_SHADER_STORAGE_BUFFER,0,stack.ints(pool,admission[committed]));
                GpuBindings.bindBases(GL43.GL_SHADER_STORAGE_BUFFER,6,stack.ints(attachments[committed],sampledLight));
            }
            light.bind(8);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[7][15],light.tableSize());com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[7][16],light.dataWordOffset());
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(locations[7][10],partial);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(locations[7][24],chain);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1i(locations[7][25],1);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[7][18],lightFeedback==null?0:1);
            if(lightFeedback!=null)lightFeedback.begin();dispatch(candidateCounts[committed]);
            if(lightFeedback!=null){com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(programs[8]);com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1ui(locations[8][0],candidateCounts[committed]);
                {PackageCpuDiagnostics.dispatch();com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.dispatchCompute(PackageLightRequests.BUCKETS/64,1,1);}barrier();lightFeedback.capture();}
            sampledPublication=displayPublication;sampledPool=pool;sampledPartial=partial;sampledChainPartial=chain;
        }
    }
    private void ensureOpen(){if(closed)throw new IllegalStateException("Package pool closed");}
    @Override public void close() {
        if(closed)return;sealFrames();closed=true;
        if(lightFeedback!=null)lightFeedback.close();
        for(int p:programs)if(p!=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(p);
        for(int[] group:new int[][]{admission,commands,instances,attachments})for(int b:group)if(b!=0)com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(b);
        for(var pass:drawPasses)if(pass!=null){if(pass.commands!=0)com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(pass.commands);if(pass.instances!=0)com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(pass.instances);}
        for(int texture:passTextures)if(texture!=0)com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteTexture(texture);
        for(int b:new int[]{metadata,selection,reservation,meshes,cursors,vertices,vertexAttributes,sampledLight,chainVisibility,drawVisibility,nativeBounds[0],nativeBounds[1]})if(b!=0)com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(b);
        if(vao!=0)com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteVertexArray(vao);
    }
}
