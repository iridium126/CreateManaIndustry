package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuGlErrors;

import java.nio.*;
import java.util.*;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryUtil;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import static com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.*;

/** Independent bit atlas, versioned replacement pages and four nonblocking table banks. */
public final class StormCollisionGpu implements AutoCloseable {
    private record Resident(Page page,int slot,int fingerprint) {
        Resident(Page page,int slot) { this(page,slot,page.fingerprint()); }
    }
    private record Table(int primaryRows,int overflow,int[] words) {}
    private static final class Bank {int buffer,texture,mask,overflow,progress,rows,storageBytes;long fence,serial;ByteBuffer staging;java.util.concurrent.CompletableFuture<Table> index;final BitSet references=new BitSet();java.util.List<Section> surfaceChanges=java.util.List.of();}
    private final Bank[] banks={new Bank(),new Bank(),new Bank(),new Bank()};
    private final java.util.concurrent.ExecutorService indexWorker=java.util.concurrent.Executors.newSingleThreadExecutor(task->{
        var thread=new Thread(task,"CMI Storm collision index");thread.setDaemon(true);return thread;
    });
    private final Map<Section,Resident> residents=new HashMap<>();
    private final LinkedHashMap<Section,Page> pending=new LinkedHashMap<>();
    private final BitSet occupied=new BitSet();
    private final ByteBuffer pageUpload=MemoryUtil.memAlloc(BYTES).order(ByteOrder.nativeOrder());
    private int atlas,capacity=8192,current=-1,building=-1;
    private long serial,published=-1,uploaded,overruns,lastUpload;
    private final Map<Section,Long> surfaceChanges=new HashMap<>();
    private java.util.function.Consumer<Section> surfaceListener;
    public void surfaceListener(java.util.function.Consumer<Section> listener){surfaceListener=listener;}
    private void changed(Section section){surfaceChanges.put(section,++serial);}
    private void surfacePublished(Bank next){
        if(surfaceListener!=null)for(var section:next.surfaceChanges)surfaceListener.accept(section);
        for(var section:next.surfaceChanges){Long version=surfaceChanges.get(section);if(version!=null&&version<=next.serial)surfaceChanges.remove(section);}
        next.surfaceChanges=java.util.List.of();
    }
    private void ensure(){
        if(atlas!=0)return;
        atlas=texture(capacity);
        for(var bank:banks){bank.buffer=GL15.glGenBuffers();bank.texture=GL11.glGenTextures();}
    }
    private static int texture(int pages){
        int depth=((pages+1023)/1024)*8;
        if(depth>GL11.glGetInteger(GL12.GL_MAX_3D_TEXTURE_SIZE))throw new IllegalStateException("Storm collision atlas exceeds device 3D texture limit");
        GpuGlErrors.begin("Allocating Storm collision atlas");
        int active=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int texture=GL11.glGenTextures();GL13.glActiveTexture(GL13.GL_TEXTURE1);GL11.glBindTexture(GL12.GL_TEXTURE_3D,texture);
        try {
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D,GL11.GL_TEXTURE_MIN_FILTER,GL11.GL_NEAREST);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D,GL11.GL_TEXTURE_MAG_FILTER,GL11.GL_NEAREST);
            GL42.glTexStorage3D(GL12.GL_TEXTURE_3D,1,GL30.GL_R32UI,128,128,depth);
            GpuGlErrors.check("Allocating Storm collision atlas");
            return texture;
        } catch(RuntimeException|LinkageError failure) {
            com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteTexture(texture);
            throw failure;
        } finally {
            GL13.glActiveTexture(active);
        }
    }
    public void offer(Map<Section,Page> ready){
        residents.keySet().removeIf(key->{if(ready.containsKey(key))return false;changed(key);return true;});pending.keySet().removeIf(key->!ready.containsKey(key));
        for(var item:ready.entrySet()){
            var old=residents.get(item.getKey());if(old!=null&&old.page.revision()==item.getValue().revision())continue;
            Page page=item.getValue();
            if(page.kind()<0){residents.put(item.getKey(),new Resident(page,page.kind()));pending.remove(item.getKey());changed(item.getKey());}
            else pending.put(item.getKey(),page);
        }
    }
    public void offer(StormCollisionCache.Changes delta){
        if(delta.reset()){for(var key:residents.keySet())changed(key);residents.clear();pending.clear();}
        for(var entry:delta.entries()){
            var key=entry.section();var page=entry.page();
            if(page==null||page.kind()==UNKNOWN){residents.remove(key);pending.remove(key);changed(key);}
            else if(page.kind()<0){residents.put(key,new Resident(page,page.kind()));pending.remove(key);changed(key);}
            else pending.put(key,page);
        }
    }
    private boolean complete(Bank bank){
        if(bank.fence==0)return true;
        int status=GL32.glClientWaitSync(bank.fence,0,0);
        if(status==GL32.GL_ALREADY_SIGNALED||status==GL32.GL_CONDITION_SATISFIED){GL32.glDeleteSync(bank.fence);bank.fence=0;return true;}
        if(status==GL32.GL_WAIT_FAILED)throw new IllegalStateException("Storm collision table fence failed");
        return false;
    }
    private void reclaim(){
        var keep=new BitSet();for(var resident:residents.values())if(resident.slot>=0)keep.set(resident.slot);
        for(int i=0;i<banks.length;i++){var bank=banks[i];if(i==current||i==building||!complete(bank))keep.or(bank.references);else bank.references.clear();}
        occupied.and(keep);
    }
    private void startTable(){
        if(building>=0||published==serial)return;
        for(int i=0;i<banks.length;i++)if(i!=current&&complete(banks[i])){
            var bank=banks[i];var rows=new HashMap<>(residents);bank.references.clear();
            rows.values().forEach(resident->{if(resident.slot>=0)bank.references.set(resident.slot);});
            bank.surfaceChanges=java.util.List.copyOf(surfaceChanges.keySet());
            bank.rows=rows.size();bank.serial=serial;bank.progress=0;
            bank.index=java.util.concurrent.CompletableFuture.supplyAsync(()->buildTable(rows),indexWorker);
            building=i;return;
        }
    }
    private static Table buildTable(Map<Section,Resident> pages) {
        var rows = new HashMap<Section,Integer>();
        pages.forEach((key, resident) -> rows.put(key, resident.slot));
        var index = table(rows);
        int length = index.words().length, count = length / 4;
        var words = Arrays.copyOf(index.words(), length + (count + 3 & ~3));
        for (int row = 0; row < count; row++) {
            int at = row * 4;
            if (words[at + 3] < 0) continue;
            words[length + row] = pages.get(new Section(words[at], words[at + 1], words[at + 2])).fingerprint;
        }
        return new Table(index.primaryRows(), index.overflow(), words);
    }

    private boolean prepareTable(Bank bank){
        if(bank.index!=null){
            if(!bank.index.isDone())return false;
            var index=bank.index.join();bank.index=null;
            bank.mask=index.primaryRows()-1;bank.overflow=index.overflow();
            int bytes=index.words().length*4;
            int capacity=Math.min((MAX_ROWS+MAX_SECTIONS)*20,Integer.highestOneBit(bytes-1)<<1);
            if(bank.staging==null)bank.staging=MemoryUtil.memAlloc(capacity).order(ByteOrder.nativeOrder());
            else if(bank.staging.capacity()<bytes)bank.staging=MemoryUtil.memRealloc(bank.staging,capacity).order(ByteOrder.nativeOrder());
            bank.staging.clear().limit(bytes);bank.staging.asIntBuffer().put(index.words());
            int active=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            try{
                GpuGlErrors.begin("Allocating Storm collision page table");
                GpuBindings.bind(GL31.GL_TEXTURE_BUFFER,bank.buffer);
                boolean grow=bank.storageBytes<bytes;
                if(grow)GpuTransfers.allocate(GL31.GL_TEXTURE_BUFFER,capacity,GL15.GL_STREAM_DRAW);
                GL13.glActiveTexture(GL13.GL_TEXTURE2);GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER,bank.texture);GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER,GL30.GL_RGBA32I,bank.buffer);
                GpuGlErrors.check("Allocating Storm collision page table");
                if(grow)bank.storageBytes=capacity;
            }catch(RuntimeException|LinkageError failure){MemoryUtil.memFree(bank.staging);bank.staging=null;throw failure;}
            finally{GL13.glActiveTexture(active);}
        }
        return true;
    }
    public void pump(int byteBudget,long nanos){
        long began=System.nanoTime();ensure();if(settled()){lastUpload=0;return;}
        reclaim();startTable();int left=byteBudget;
        if(building>=0&&prepareTable(banks[building])){
            var bank=banks[building];int n=Math.min(left/2,bank.staging.limit()-bank.progress);n-=n%16;
            if(n>0){var part=bank.staging.duplicate();part.position(bank.progress).limit(bank.progress+n);GpuBindings.bind(GL31.GL_TEXTURE_BUFFER,bank.buffer);GpuTransfers.upload(GL31.GL_TEXTURE_BUFFER,bank.progress,part);bank.progress+=n;left-=n;uploaded+=n;}
            if(bank.progress==bank.staging.limit()){published=bank.serial;surfacePublished(bank);current=building;building=-1;}
        }
        while(left>=BYTES&&!pending.isEmpty()&&System.nanoTime()-began<nanos){
            var iterator=pending.entrySet().iterator();var item=iterator.next();int slot=occupied.nextClearBit(0);
            if(slot>=capacity){
                int old=atlas,next=texture(Math.multiplyExact(capacity,2));
                GL43.glCopyImageSubData(old,GL12.GL_TEXTURE_3D,0,0,0,0,next,GL12.GL_TEXTURE_3D,0,0,0,0,128,128,((capacity+1023)/1024)*8);
                com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteTexture(old);atlas=next;capacity*=2;
            }
            occupied.set(slot);pageUpload.clear();pageUpload.asIntBuffer().put(item.getValue().words());
            GL13.glActiveTexture(GL13.GL_TEXTURE1);GL11.glBindTexture(GL12.GL_TEXTURE_3D,atlas);
            com.iridium126.createmanaindustry.client.particles.engine.ParticleGLUtil.prepareClientUpload();
            GpuTransfers.texture3d(GL12.GL_TEXTURE_3D,0,(slot&31)*4,((slot>>>5)&31)*4,(slot>>>10)*8,4,4,8,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,pageUpload);
            residents.put(item.getKey(),new Resident(item.getValue(),slot));iterator.remove();changed(item.getKey());left-=BYTES;uploaded+=BYTES;
        }
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);lastUpload=System.nanoTime()-began;if(lastUpload>nanos)overruns++;
    }
    public void bind(int program){
        var space=ParticleSpace.stagedEffects();
        org.lwjgl.opengl.GL41.glProgramUniform3i(program,GpuUniforms.loc(program,"uStormSectionOrigin"),
                space.x()>>4,space.y()>>4,space.z()>>4);
        bindSingle(program);
    }
    private void bindSingle(int program){
        boolean ready=current>=0;
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(program,GpuUniforms.loc(program,"uStormCollisionOn"),ready?1:0);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(program,GpuUniforms.loc(program,"uStormCollisionRevision"),ready?(int)banks[current].serial:0);
        if(!ready)return;
        GpuBindings.texture(1,GL12.GL_TEXTURE_3D,atlas);
        GpuBindings.texture(2,GL31.GL_TEXTURE_BUFFER,banks[current].texture);
        GpuUniforms.sampler(program,"uStormCollisionAtlas",com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_STORM_ATLAS);
        GpuUniforms.sampler(program,"uStormCollisionTable",com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_STORM_TABLE);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(program,GpuUniforms.loc(program,"uStormCollisionMask"),banks[current].mask);
        GpuUniforms.uniform1ui(program,GpuUniforms.loc(program,"uStormCollisionOverflow"),banks[current].overflow);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }
    public void submitted(){if(current<0)return;var bank=banks[current];if(bank.fence!=0)GL32.glDeleteSync(bank.fence);bank.fence=GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE,0);}
    public long revision(){return current<0?-1:banks[current].serial;}
    public int tableSize(){return current<0?0:banks[current].mask+1+banks[current].overflow;}
    public int ready(){return current<0?0:banks[current].rows;}
    boolean published(Section key, Page page) {
        var resident = residents.get(key);
        return current >= 0 && resident != null && resident.page == page && !surfaceChanges.containsKey(key);
    }
    public boolean settled(){return pending.isEmpty()&&building<0&&published==serial;}
    public long uploaded(){return uploaded;}
    public long bytes(){long bytes=(long)capacity*BYTES;for(var bank:banks)bytes+=bank.storageBytes;return atlas==0?0:bytes;}
    public String stats(){return "gpuReady="+ready()+" pages="+occupied.cardinality()+" bytes="+bytes()+" uploadBytes="+uploaded+" uploadNs="+lastUpload+" overruns="+overruns;}
    public String profilingReport(){return "ready="+ready()+"; pages="+occupied.cardinality()+"; memory="+com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.bytes(bytes())
            +"; uploaded total="+com.iridium126.createmanaindustry.client.gpu.profile.ProfileReportFormat.bytes(uploaded)
            +String.format(java.util.Locale.ROOT,"; upload latest=%.3f ms",lastUpload/1e6)+(overruns==0?"":"; overruns="+overruns);}
    @Override public void close(){
        indexWorker.shutdown();
        for(var bank:banks){if(bank.fence!=0)GL32.glDeleteSync(bank.fence);if(bank.staging!=null)MemoryUtil.memFree(bank.staging);if(bank.buffer!=0)com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(bank.buffer);if(bank.texture!=0)com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteTexture(bank.texture);}
        if(atlas!=0)com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames.deleteTexture(atlas);MemoryUtil.memFree(pageUpload);
    }
}
