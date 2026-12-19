package com.iridium126.createmanaindustry.client.render.mist;

import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectProgram;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import org.lwjgl.system.MemoryUtil;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.lwjgl.opengl.GL45.*;

/** One bounded worker queue and a 4x4x2 atlas. No world or GL access on workers. */
final class MistFields {
    private static final int SIDE = 66;
    private static final Entry[] entries = new Entry[32];
    private static final float[] params = new float[128];
    private static ThreadPoolExecutor workers;
    private static int texture, empty, uploads, submissions;
    private static final int[] slots = new int[32];
    record Key(BlockPos pos, UUID owner, int radius, long geometry) {
        boolean matches(BlockPos p, UUID id) {
            return pos.equals(p) && java.util.Objects.equals(owner,id);
        }
    }
    static final class Entry {
        Key active, target;
        Key key() { return target!=null ? target : active; }

        void cancel() {
            if (pending!=null) {
                pending.cancel(true);
                workers.remove((Runnable)pending);
                pending=null;
            }
            target=null;
        }
        Future<MistDiffusion.Field> pending;
        MistDiffusion.Field field;
        double start;
    }

    // Packed source order can change with camera priority or when a neighbor is sealed.
    // Reserve existing atlas slots first so neither event restarts unrelated fronts.
    static void begin(int visible) {
        uploads = submissions = 0;
        Arrays.fill(slots,-1);
        int free=-1;
        for (int bits=visible;bits!=0;bits&=bits-1) {
            int i=Integer.numberOfTrailingZeros(bits);
            var source=MistClientHandler.source(i);
            for (int j=0;j<entries.length;j++) {
                var entry=entries[j];
                if (entry==null || entry.key()==null || (free & (1<<j))==0) continue;
                if (entry.key().matches(source.pos(),source.owner())) {
                    slots[i]=j;
                    free &= ~(1<<j);
                    break;
                }
            }
        }
        for (int bits=visible;bits!=0;bits&=bits-1) {
            int i=Integer.numberOfTrailingZeros(bits);
            if (slots[i]>=0) continue;
            slots[i]=Integer.numberOfTrailingZeros(free);
            free &= free-1;
        }
    }

    static void sealed(BlockPos pos) {
        for (var entry:entries) if (entry!=null && entry.key()!=null && entry.key().pos.equals(pos)) {
            entry.cancel();
            entry.active=null;
            entry.field=null;
        }
    }

    static boolean prepare(int index, MistClientHandler.Source source, long geometry,
                           List<MistDiffusion.Obstacle> sections, boolean complete, double time) {
        int slot=slots[index];
        var entry = entries[slot];
        if (entry == null) entries[slot] = entry = new Entry();
        int base=index*4;
        var key = new Key(source.pos(),source.owner(),Mth.clamp(Mth.ceil(source.extent()),1,32),geometry);
        return update(entry,key,sections,complete,time,slot,base);
    }

    static boolean update(Entry entry, Key key, List<MistDiffusion.Obstacle> sections,
                          boolean complete, double time, int slot, int base) {
        if (entry.key()!=null && !entry.key().matches(key.pos,key.owner)) {
            entry.cancel();
            entry.active=null;
            entry.field=null;
        }
        if (!complete) return reuse(entry,slot,base,time);
        if (!key.equals(entry.key())) {
            entry.cancel();
            if (key.equals(entry.active)) return reuse(entry,slot,base,time);
            if (sections.isEmpty() && entry.field==null) {
                entry.active=key;
            } else {
                if (submissions>=4) return reuse(entry,slot,base,time);
                submissions++;
                if (workers==null) workers=new ThreadPoolExecutor(2,2,10,TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(32), runnable -> {
                    var thread = new Thread(runnable,"CMI mist diffusion");
                    thread.setDaemon(true);
                    return thread;
                });
                var snapshot=List.copyOf(sections);
                var old=entry.field;
                boolean open=entry.active!=null && old==null;
                entry.target=key;
                entry.pending=workers.submit(() -> MistDiffusion.solve(key.pos,key.radius,snapshot,old,open));
            }
        }
        if (entry.pending!=null) {
            if (!entry.pending.isDone() || uploads>=4) return reuse(entry,slot,base,time);
            try {
                var field=entry.pending.get();
                upload(slot,field);
                uploads++;
                entry.start=time;
                entry.field=field;
                entry.active=entry.target;
                entry.target=null;
                entry.pending=null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return reuse(entry,slot,base,time);
            } catch (ExecutionException e) {
                throw new IllegalStateException("Mist diffusion failed",e.getCause());
            }
        }
        return reuse(entry,slot,base,time);
    }

    private static boolean reuse(Entry entry,int slot,int base,double time) {
        if (entry.active==null) return false;
        var field=entry.field;
        params[base]=field==null ? 0 : field.side();
        params[base+1]=field==null ? 0 : field.scale();
        params[base+2]=(float)Math.max(0,Math.min(2,(time-entry.start)/20));
        params[base+3]=slot;
        return true;
    }

    private static void allocate() {
        if (texture!=0) return;
        texture=glCreateTextures(GL_TEXTURE_3D);
        glTextureStorage3D(texture,1,GL_RGBA8,4*SIDE,4*SIDE,2*SIDE);
        glTextureParameteri(texture,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTextureParameteri(texture,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
    }

    private static void upload(int index, MistDiffusion.Field field) {
        allocate();
        var bytes=MemoryUtil.memAlloc(field.rgba().length);
        int binding=glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int align=glGetInteger(GL_UNPACK_ALIGNMENT);
        int row=glGetInteger(GL_UNPACK_ROW_LENGTH), height=glGetInteger(GL_UNPACK_IMAGE_HEIGHT);
        int x=glGetInteger(GL_UNPACK_SKIP_PIXELS), y=glGetInteger(GL_UNPACK_SKIP_ROWS), z=glGetInteger(GL_UNPACK_SKIP_IMAGES);
        try {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER,0);
            glPixelStorei(GL_UNPACK_ALIGNMENT,1);
            glPixelStorei(GL_UNPACK_ROW_LENGTH,0);
            glPixelStorei(GL_UNPACK_IMAGE_HEIGHT,0);
            glPixelStorei(GL_UNPACK_SKIP_PIXELS,0);
            glPixelStorei(GL_UNPACK_SKIP_ROWS,0);
            glPixelStorei(GL_UNPACK_SKIP_IMAGES,0);
            int n=field.side();
            glTextureSubImage3D(texture,0,(index&3)*SIDE,((index>>2)&3)*SIDE,(index>>4)*SIDE,
                    n,n,n,GL_RGBA,GL_UNSIGNED_BYTE,bytes.put(field.rgba()).flip());
        } finally {
            glPixelStorei(GL_UNPACK_ALIGNMENT,align);
            glPixelStorei(GL_UNPACK_ROW_LENGTH,row);
            glPixelStorei(GL_UNPACK_IMAGE_HEIGHT,height);
            glPixelStorei(GL_UNPACK_SKIP_PIXELS,x);
            glPixelStorei(GL_UNPACK_SKIP_ROWS,y);
            glPixelStorei(GL_UNPACK_SKIP_IMAGES,z);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER,binding);
            MemoryUtil.memFree(bytes);
        }
    }

    static void bind(WorldEffectProgram shader) {
        if (texture==0 && empty==0) {
            empty=glCreateTextures(GL_TEXTURE_3D);
            glTextureStorage3D(empty,1,GL_RGBA8,1,1,1);
        }
        glBindTextureUnit(12,texture==0 ? empty : texture);
        glBindSampler(12,0);
        shader.getUniform("CmiMistField").setInt(12);
        shader.getUniform("CmiMistGrid").setColors(params);
    }

    static void close() {
        if (workers!=null) workers.shutdownNow();
        workers=null;
        Arrays.fill(entries,null);
        if (texture!=0) glDeleteTextures(texture);
        if (empty!=0) glDeleteTextures(empty);
        texture=empty=0;
    }
}
