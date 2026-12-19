package com.iridium126.createmanaindustry.client.render.mist;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing;
import com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver;
import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectProgram;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;

import java.util.*;

/** Client-only occlusion. Never removes a gameplay source or modifies its radius. */
@EventBusSubscriber(modid=CreateManaIndustry.MODID,value=Dist.CLIENT)
public final class MistOcclusion {
    private static final Map<Long,MistGeometry> sections = new HashMap<>();
    private static final Set<Long> invalid = new HashSet<>();
    private static final float[] lookup = new float[32*4], rotations = new float[32*4];
    private static final Batch[] batches = new Batch[32];
    private static final Slot[] slots = new Slot[32 + MistDepthAtlas.FINE_SLOTS];
    private static final List<Job> moving = new ArrayList<>();
    private static final GpuTimestampRing motionTimer = timer("dynamic");
    private static long frame, generation;
    private static int builds;
    private static ClientLevel current;

    private static GpuTimestampRing timer(String name) {
        return new GpuTimestampRing(4,null,(f,g,ms) ->
                GpuTimingObserver.sample("world.effect.mist.occlusion."+name,f,g,Double.NaN,ms));
    }

    private record Job(int slot, int size, List<Draw> draws) {}
    private record Slot(BlockPos pos, UUID owner, int size, long motion) {}
    record Draw(MistGeometry.Mesh mesh, Matrix4f transform, int exclude, int faces) {
        Draw(MistGeometry.Mesh mesh, Matrix4f transform, int exclude) {
            this(mesh,transform,exclude,faceMask(transform,.5f,1.5f));
        }
    }

    // Conservative sphere against the four planes of each 90 degree pyramid.
    static int faceMask(Matrix4f matrix, float center, float half) {
        var p = matrix.transformPosition(new org.joml.Vector3f(center));
        float margin = half * 2.45f;
        int mask = 0;
        for (int axis = 0; axis < 3; axis++) {
            float edge = Math.max(Math.abs(p.get((axis+1)%3)),Math.abs(p.get((axis+2)%3))) - margin;
            if (p.get(axis) >= edge) mask |= 1 << (2*axis);
            if (-p.get(axis) >= edge) mask |= 2 << (2*axis);
        }
        return mask;
    }

    static void invalidate(BlockPos pos) {
        if (sections.isEmpty()) return;
        for (int x=(pos.getX()-1)>>4; x<=(pos.getX()+1)>>4; x++)
            for (int y=(pos.getY()-1)>>4; y<=(pos.getY()+1)>>4; y++)
                for (int z=(pos.getZ()-1)>>4; z<=(pos.getZ()+1)>>4; z++) {
                    long key = SectionPos.asLong(x,y,z);
                    if (sections.containsKey(key)) invalid.add(key);
                }
    }

    static void invalidateChunk(int x, int z) {
        for (long key : sections.keySet())
            if (Math.abs(SectionPos.x(key)-x)<=1 && Math.abs(SectionPos.z(key)-z)<=1) invalid.add(key);
    }

    @SubscribeEvent public static void load(ChunkEvent.Load event) { changed(event); }
    @SubscribeEvent public static void unload(ChunkEvent.Unload event) { changed(event); }
    private static void changed(ChunkEvent event) {
        if (!(event.getLevel() instanceof ClientLevel level) || level != Minecraft.getInstance().level
                || !MistClientHandler.isMistActive()) return;
        var p = event.getChunk().getPos();
        Minecraft.getInstance().execute(() -> MistClientHandler.chunkChanged(p.x,p.z));
    }

    static void release() {
        if (current == null) return;
        if (RenderSystem.isOnRenderThread()) close();
        else RenderSystem.recordRenderCall(MistOcclusion::close);
    }

    public static void prepare(MistClientHandler.Coverage coverage, long token) {
        var mc = Minecraft.getInstance();
        var level = mc.level;
        if (level != current) {
            close();
            current = level;
        }
        frame++;
        builds = 0;
        double time = level.getGameTime()+mc.getTimer().getGameTimeDeltaPartialTick(true);
        moving.clear();
        for (long key : invalid) {
            var old = sections.remove(key);
            if (old != null) old.close();
        }
        invalid.clear();
        if (GpuTimingObserver.active()) {
            motionTimer.poll();
        }
        if ((frame & 31) == 0) sections.values().removeIf(section -> {
            if (frame-section.used <= 60) return false;
            section.close();
            return true;
        });
        int visible = 0;
        for (int mask : coverage.masks()) visible |= mask;
        MistFields.begin(visible);
        var spaces = MistSpaces.snapshot(level);
        MistContraptions.prepare(level,spaces,frame);
        var camera = mc.gameRenderer.getMainCamera().getPosition();
        int fineCount = 0;
        for (int bits = visible; bits != 0; bits &= bits-1) {
            int i = Integer.numberOfTrailingZeros(bits);
            var source = MistClientHandler.source(i);
            int base = i * 4;
            lookup[base] = -1; // Only a cold start lacks a previous field.
            lookup[base+3] = source.owner() == null ? 0 : 1;
            MistSpaces.Space home = null;
            for (var space : spaces) if (Objects.equals(space.id(),source.owner())) home = space;
            if (home == null) continue;
            var inverse = new Quaterniond(home.rotation()).conjugate();
            rotations[base] = (float)inverse.x;
            rotations[base+1] = (float)inverse.y;
            rotations[base+2] = (float)inverse.z;
            rotations[base+3] = (float)inverse.w;
            if (batches[i] == null) batches[i] = new Batch();
            var batch = batches[i];
            batch.start();
            for (var space : spaces) batch.collect(level,source,space,home == space,inverse);
            batch.relative = MistContraptions.collect(source,inverse,batch,batch.relative);
            if (!MistFields.prepare(i,source,batch.geometry,batch.fixed,batch.complete,time)) continue;
            if (batch.dynamic.isEmpty()) {
                lookup[base] = -2; // No dynamic blockers.
                continue;
            }
            double edge = camera.distanceTo(source.center()) - source.extent();
            boolean high = batch.mechanical && edge < 16 && fineCount < MistDepthAtlas.FINE_SLOTS;
            int size = high ? 256 : edge > 32 ? 64 : 128;
            int slot = high ? fineCount++ : i;
            int key = high ? 32 + slot : slot;
            var old = slots[key];
            boolean rebuild = old == null || !old.pos.equals(source.pos()) || !Objects.equals(old.owner, source.owner())
                    || old.size != size;
            long motion = batch.motion();
            if (rebuild || old.motion != motion)
                moving.add(new Job(slot,size,batch.dynamic));
            slots[key] = new Slot(source.pos(),source.owner(),size,motion);
            lookup[base] = slot;
            lookup[base+1] = size == 64 ? 1 : 0;
            lookup[base+2] = high ? 1 : 0;
        }
        if (!moving.isEmpty()) {
            try {
                MistDepthAtlas.begin();
                draw(moving,motionTimer,token);
            } catch (RuntimeException failure) {
                Arrays.fill(slots,null);
                throw failure;
            }
        }
    }

    private static void draw(List<Job> jobs, GpuTimestampRing timer, long token) {
        if (jobs.isEmpty()) return;
        boolean timed = GpuTimingObserver.active() && timer.begin(true,token,-1);
        try {
            for (var job : jobs) MistDepthAtlas.render(job.slot,job.size,job.draws);
        } finally {
            if (timed) timer.end(true);
        }
    }

    static final class Batch {
        final List<MistDiffusion.Obstacle> fixed = new ArrayList<>();
        final List<Draw> dynamic = new ArrayList<>();
        boolean complete, mechanical;
        void start() {
            fixed.clear();
            dynamic.clear();
            complete = true;
            mechanical = false;
            geometry = relative = 1;
        }
        long geometry = 1, relative = 1;

        void sweep(MistSweep.Placed placed) {
            fixed.add(placed);
            geometry = 31*geometry + placed.hashCode();
        }

        long motion() {
            long hash = relative;
            for (var draw : dynamic) hash = 31*hash + draw.transform.hashCode() + draw.mesh.buffer;
            return hash;
        }

        void collect(ClientLevel level, MistClientHandler.Source source, MistSpaces.Space space,
                        boolean home, Quaterniond inverse) {
            Vec3 p = home ? Vec3.atCenterOf(source.pos()) : space.localCenter(source.center());
            var rotation = home ? new Quaterniond() : new Quaterniond(inverse).mul(space.rotation());
            double r = source.extent() + 1.5;
            int x0 = Math.max(space.x0(),section(p.x-r)), x1 = Math.min(space.x1(),section(p.x+r));
            int y0 = Math.max(space.y0(),section(p.y-r)), y1 = Math.min(space.y1(),section(p.y+r));
            int z0 = Math.max(space.z0(),section(p.z-r)), z1 = Math.min(space.z1(),section(p.z+r));
            if (y0 > y1 || z0 > z1) return;
            for (int x=x0; x<=x1; x++) for (int z=z0; z<=z1; z++) {
                var chunk = space.chunks().get(x,z);
                if (chunk == null) continue;
                for (int y=y0; y<=y1; y++) {
                    int index = chunk.getSectionIndexFromSectionY(y);
                    if (index < 0 || index >= chunk.getSections().length) continue;
                    var section = chunk.getSection(index);
                    if (section.hasOnlyAir()) continue;
                    double dx = x*16.-p.x, dy = y*16.-p.y, dz = z*16.-p.z;
                    if (gap(dx)+gap(dy)+gap(dz) > r*r) continue;
                    long key = SectionPos.asLong(x,y,z);
                    var data = sections.get(key);
                    if (data == null || data.section != section) {
                        if (builds >= 6) {
                            complete=false;
                            continue;
                        }
                        builds++;
                        if (data != null) data.close();
                        data = new MistGeometry(level,new BlockPos(x<<4,y<<4,z<<4),section,++generation);
                        sections.put(key,data);
                    }
                    data.used = frame;
                    if (data.snapshot.boxes().length > 0) {
                        if (home) {
                            geometry = 31*geometry + data.signature;
                            fixed.add(data.snapshot);
                        } else {
                            var offset = rotation.transform(new Vector3d(dx,dy,dz));
                            var matrix = new Matrix4f().translation((float)offset.x,(float)offset.y,(float)offset.z)
                                    .rotate(new Quaternionf(rotation));
                            var draw = new Draw(data.mesh(),matrix,-1,faceMask(matrix,8,9));
                            relative = 31*relative + data.generation;
                            dynamic.add(draw);
                        }
                    }
                    for (var pos : data.rotors) {
                        if (home && pos.equals(source.pos())) continue;
                        var delta = Vec3.atCenterOf(pos).subtract(p);
                        if (delta.lengthSqr() > r*r) continue;
                        mechanical = true;
                        var offset = rotation.transform(new Vector3d(delta.x,delta.y,delta.z));
                        var matrix = new Matrix4f().translation((float)offset.x,(float)offset.y,(float)offset.z)
                                .rotate(new Quaternionf(rotation));
                        MistRotors.collect(level,pos,matrix,this,home);
                    }
                }
            }
        }

        private static double gap(double d) {
            double gap = Math.max(0,Math.abs(d+8)-8);
            return gap*gap;
        }
        private static int section(double coordinate) { return (int)Math.floor(coordinate/16); }
    }

    public static void bind(WorldEffectProgram shader) {
        MistDepthAtlas.bind(shader);
        MistFields.bind(shader);
        shader.getUniform("CmiMistOcclusion").setColors(lookup);
        shader.getUniform("CmiMistRotation").setColors(rotations);
    }

    public static void close() {
        sections.values().forEach(section -> section.close());
        sections.clear();
        invalid.clear();
        Arrays.fill(slots,null);
        MistFields.close();
        moving.clear();
        Arrays.fill(batches,null);
        MistRotors.clear();
        MistContraptions.clear();
        MistDepthAtlas.close();
        motionTimer.close();
        current = null;
    }
}
