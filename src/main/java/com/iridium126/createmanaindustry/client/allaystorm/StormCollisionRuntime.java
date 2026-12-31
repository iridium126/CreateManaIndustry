package com.iridium126.createmanaindustry.client.allaystorm;

import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.ChunkEvent;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.packages.world.*;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastPacket;
import com.iridium126.createmanaindustry.client.particles.engine.StormSurfaceCapture;
import com.iridium126.createmanaindustry.client.particles.engine.FeatherSupportGpu;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.RenderTerrain;
import static com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.*;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import org.lwjgl.opengl.*;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;

/** Complete active geometry demand; independent capacity and compact GPU storage. */
@EventBusSubscriber(modid="createmanaindustry",value=Dist.CLIENT)
public final class StormCollisionRuntime implements AutoCloseable {
    /** Diagnostic generation of the atlas/table currently consumed by the shader. */
    public static long profileResourceGeneration(){return current==null?-1:current.gpu.revision();}
    private static StormCollisionRuntime current;
    private final ClientLevel level;
    private final StormCollisionCache cache=new StormCollisionCache();
    private final StormCollisionGpu gpu=new StormCollisionGpu();
    private final StormTerrainEdits edits=new StormTerrainEdits();
    private final StormMovingTerrain.Source sable;
    private StormMovingTerrain.Snapshot moving=StormMovingTerrain.EMPTY, movingUploaded;
    private AABB movingDemand;
    private int movingBuffer, movingTexture;
    private long glMovingTick=Long.MIN_VALUE;
    private boolean glMovingAdvance;
    private int movingRevision;
    private boolean wasMoving;
    private record CellChanges(BitSet affected, BitSet written) {
        CellChanges() { this(new BitSet(4096), new BitSet(4096)); }
    }
    private final Map<Section,CellChanges> blockChanges = new HashMap<>();
    private long lastActive;
    private long nativeCaptureTick=Long.MIN_VALUE;
    private StormCollisionCache.Cursor gpuCursor;
    private final Map<Section,Long> featherDemand=new HashMap<>();
    private final Map<Section,Long> motionDemand=new HashMap<>();
    private record ShaftCoverage(double bottom, long expires) {}
    private final Map<com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Shaft,ShaftCoverage> shaftDemand=new HashMap<>();
    private long featherExpiry=Long.MAX_VALUE;
    private final Map<Section,Integer> impactDemand=new HashMap<>();
    private final StormTerrainCoverage coverage = new StormTerrainCoverage();
    private boolean demandDirty = true;
    private final StormCollisionDemand leases=new StormCollisionDemand();
    private Set<Section> activeDemand=Set.of();
    private long demandNanos = -1;
    private String error="";
    private final BlockPos.MutableBlockPos position=new BlockPos.MutableBlockPos();
    private StormCollisionRuntime(ClientLevel level){
        this.level=level;
        sable=optionalSable(level,CreateManaIndustry.SABLE_ACTIVE);
    }
    private static StormMovingTerrain.Source optionalSable(ClientLevel level,boolean loaded){
        return loaded?new StormSableTerrain(level):null;
    }
    public static void refresh(boolean active,Vec3 center,float radius,ClientboundStormWavePacket[] attacks){
        var level=Minecraft.getInstance().level;if(current!=null&&current.level!=level)reset();
        if(level==null)return;
        if(current!=null&&level.getGameTime()>=current.featherExpiry){
            if(current.featherDemand.entrySet().removeIf(e->e.getValue()<=level.getGameTime()))current.demandDirty = true;
            current.featherExpiry=current.featherDemand.values().stream().mapToLong(Long::longValue).min().orElse(Long.MAX_VALUE);
        }
        if (current != null && !current.motionDemand.isEmpty()
                && current.motionDemand.values().removeIf(expiry -> expiry <= level.getGameTime())) current.demandDirty = true;
        if (current != null && current.shaftDemand.values().removeIf(shaft -> shaft.expires() <= level.getGameTime())) current.demandDirty = true;
        if(!active&&(current==null||current.featherDemand.isEmpty()&&current.motionDemand.isEmpty()&&current.impactDemand.isEmpty())){if(current!=null&&level.getGameTime()-current.lastActive>20)reset();return;}
        if(current==null)current=new StormCollisionRuntime(level);
        if (level.getGameTime() % 20 == 0) for (var shaft : StormGeodeClient.INSTANCE.shafts())
            retainShaft(new com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Shaft(
                    shaft.entrance(), shaft.shaftRadius()), shaft.center().y - 1);
        current.lastActive=level.getGameTime();current.demand(active,center,radius,attacks);
    }
    private static final class Returning {final ClientboundStormWavePacket packet;final java.util.Set<Integer> members=new java.util.HashSet<>();Returning(ClientboundStormWavePacket p){packet=p;}}
    private final Map<Integer,Returning> returning=new HashMap<>();
    public static void clearReturns(){if(current!=null){current.returning.clear();current.crewUntil=0;current.shaftDemand.clear();current.demandDirty = true;}}
    static void retainShaft(com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Shaft shaft, double bottom) {
        if (current == null || shaft.radius() <= 0 || bottom > shaft.mouth().y) return;
        // Keep the climb covered after the attacking site/ring retires.
        long ticks = 20L * 62;
        var previous = current.shaftDemand.get(shaft);
        current.shaftDemand.put(shaft, new ShaftCoverage(previous == null ? bottom : Math.min(bottom, previous.bottom()),
                current.level.getGameTime() + ticks));
        if (previous == null || bottom < previous.bottom()) current.demandDirty = true;
    }
    private long crewUntil;
    static void crewReleased() {
        if(current!=null)current.crewUntil=current.level.getGameTime()+1240;
    }
    static boolean crewReturning(){
        return current!=null&&current.level.getGameTime()<current.crewUntil;
    }
    public static boolean returning(){return current!=null&&!current.returning.isEmpty();}
    public static void completed(ClientboundStormWavePacket packet,long[] ranks){if(current==null)return;var set=java.util.BitSet.valueOf(ranks);for(int rank=set.nextSetBit(0);rank>=0;rank=set.nextSetBit(rank+1))if(rank>=packet.members().length||!AllayStormRuntime.INSTANCE.livingMember(packet.members()[rank]))set.clear(rank);if(set.isEmpty())return;StarfallGpuBuffers.INSTANCE.trackReturn(packet,set.toLongArray());var record=current.returning.computeIfAbsent(packet.waveId(),k->new Returning(packet));for(int rank=set.nextSetBit(0);rank>=0;rank=set.nextSetBit(rank+1))record.members.add(packet.members()[rank]);}
    /** Transfer ownership to the outer loop without fabricating a home-arrival ACK. */
    public static void detachReturn(int member){
        if(current==null)return;
        for(var it=current.returning.values().iterator();it.hasNext();){var record=it.next();if(record.members.remove(member)){if(record.members.isEmpty())it.remove();}}
    }
    public static void arrived(int id,int member){StarfallGpuBuffers.INSTANCE.arrived(id,member);if(current==null)return;var record=current.returning.get(id);if(record!=null&&record.members.remove(member)){if(record.members.isEmpty())current.returning.remove(id);}}
    public static void claimed(ClientboundStormWavePacket packet){if(current==null)return;for(var it=current.returning.values().iterator();it.hasNext();){var record=it.next();if(record.packet.waveId()==packet.waveId())continue;for(int m:packet.members())record.members.remove(m);if(record.members.isEmpty())it.remove();}}
    public static void dead(int member){if(current==null)return;for(var it=current.returning.values().iterator();it.hasNext();){var r=it.next();if(r.members.remove(member)&&r.members.isEmpty())it.remove();}}
    public static void retainFeathers(Collection<Section> sections,long ticks){
        var level=Minecraft.getInstance().level;if(level==null||sections.isEmpty())return;
        if(current!=null&&current.level!=level)reset();if(current==null)current=new StormCollisionRuntime(level);
        long expiry=level.getGameTime()+ticks;boolean changed=false;
        for(var section:sections)changed|=current.featherDemand.put(section,expiry)==null;
        current.featherExpiry=Math.min(current.featherExpiry,expiry);if(changed)current.demandDirty = true;
    }
    public static void interactionDestination(Vec3 point) {
        int x = net.minecraft.core.SectionPos.blockToSectionCoord(point.x);
        int y = net.minecraft.core.SectionPos.blockToSectionCoord(point.y);
        int z = net.minecraft.core.SectionPos.blockToSectionCoord(point.z);
        var level = Minecraft.getInstance().level;
        if (level == null) return;
        if (current != null && current.level != level) reset();
        if (current == null) current = new StormCollisionRuntime(level);
        long expiry = level.getGameTime() + 40;
        boolean added = false;
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) for (int k = -1; k <= 1; k++)
            added |= current.motionDemand.put(new Section(x + i, y + j, z + k), expiry) == null;
        current.demandDirty |= added;
    }
    public static void releaseFeathers(){
        if(current==null||current.featherDemand.isEmpty())return;
        current.featherDemand.clear();current.featherExpiry=Long.MAX_VALUE;current.demandDirty = true;
    }
    /** Keeps the shared collision publication resident for a transient impact volume. */
    public static void retainImpact(Collection<Section> sections){
        var level=Minecraft.getInstance().level;if(level==null||sections.isEmpty())return;
        if(current!=null&&current.level!=level)reset();if(current==null)current=new StormCollisionRuntime(level);
        for(var section:sections)if(current.impactDemand.merge(section,1,Integer::sum)==1)current.demandDirty = true;
    }
    public static void releaseImpact(Collection<Section> sections){
        if(current==null)return;
        for(var section:sections)current.impactDemand.computeIfPresent(section,(key,count)->{
            if(count>1)return count-1;
            current.demandDirty = true;
            return null;
        });
    }
    // Each envelope spans both the launch/return volume and one destination.
    private void waveEnvelope(Vec3 center, double pad, ClientboundStormWavePacket p) {
        double minX=center.x-pad,maxX=center.x+pad,minZ=center.z-pad,maxZ=center.z+pad,minY=center.y-20,maxY=center.y+20;
        double attackPad=p.helixAttack()?p.helix().radius()*1.6+20:p.column()?24:p.crownRadius()+20;
        minX=Math.min(minX,p.centerX()-attackPad);maxX=Math.max(maxX,p.centerX()+attackPad);
        minZ=Math.min(minZ,p.centerZ()-attackPad);maxZ=Math.max(maxZ,p.centerZ()+attackPad);
        minY=Math.min(minY,p.column()?p.landings()[1]-12:p.centerY()-12);maxY=Math.max(maxY,p.crownY()+20);
        if(p.dome()){maxY=Math.max(maxY,p.centerY()+40);minY=Math.min(minY,p.centerY()-20);}
        float[] route=p.helixAttack()?p.helix().controls():p.path();
        for(int i=0;i<route.length;i+=3){minX=Math.min(minX,route[i]-attackPad);maxX=Math.max(maxX,route[i]+attackPad);minY=Math.min(minY,route[i+1]-attackPad);maxY=Math.max(maxY,route[i+1]+attackPad);minZ=Math.min(minZ,route[i+2]-attackPad);maxZ=Math.max(maxZ,route[i+2]+attackPad);}
        coverage.include(minX,minY,minZ,maxX,maxY,maxZ);
    }

    private void localEnvelopes(Vec3 center, double pad) {
        for (var frame : StormRingClient.INSTANCE.frames()) {
            double minX=center.x-pad,maxX=center.x+pad,minZ=center.z-pad,maxZ=center.z+pad,minY=center.y-20,maxY=center.y+20;
            var a=frame.center();
            var b=frame.shot()==null?a:a.add(frame.axis().scale(frame.shot().distance()));
            minX=Math.min(minX,Math.min(a.x,b.x)-12);maxX=Math.max(maxX,Math.max(a.x,b.x)+12);
            minY=Math.min(minY,Math.min(a.y,b.y)-12);maxY=Math.max(maxY,Math.max(a.y,b.y)+12);
            minZ=Math.min(minZ,Math.min(a.z,b.z)-12);maxZ=Math.max(maxZ,Math.max(a.z,b.z)+12);
            coverage.include(minX,minY,minZ,maxX,maxY,maxZ);
        }
        for (var geode : StormGeodeClient.INSTANCE.frames()) {
            double minX=center.x-pad,maxX=center.x+pad,minZ=center.z-pad,maxZ=center.z+pad,minY=center.y-20,maxY=center.y+20;
            double extent = geode.radius() + 12;
            var point = geode.body() == null ? null : StormGeodeClient.bodyCenter(geode.body(), 0);
            if (point == null) point = geode.center();
            minX = Math.min(minX, point.x - extent); maxX = Math.max(maxX, point.x + extent);
            minY = Math.min(minY, point.y - extent); maxY = Math.max(maxY, point.y + extent);
            minZ = Math.min(minZ, point.z - extent); maxZ = Math.max(maxZ, point.z + extent);
            if (geode.phase() <= com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.LIFT) {
                maxY = Math.max(maxY, geode.entrance().y + extent);
            }
            coverage.include(minX,minY,minZ,maxX,maxY,maxZ);
        }
    }

    private void demand(boolean active,Vec3 center,float radius,ClientboundStormWavePacket[] attacks){
        coverage.begin(minStaticSection(level), maxStaticSection(level) - 1);
        if (active) {
            double pad = radius * 1.15 + 20;
            coverage.include(center.x-pad, center.y-20, center.z-pad, center.x+pad, center.y+20, center.z+pad);
            for (var attack : attacks) if (attack != null && !attack.abort()) waveEnvelope(center, pad, attack);
            for (var record : returning.values()) waveEnvelope(center, pad, record.packet);
            localEnvelopes(center, pad);
        }
        if (sable != null) movingDemand = active ? coverage.movingBounds() : null;
        long tick = level.getGameTime();
        boolean changed = coverage.finish() || demandDirty;
        if(!changed&&!leases.due(tick))return;
        boolean measure = com.iridium126.createmanaindustry.client.particles.engine.ParticleDiagnostics.INSTANCE.enabled();
        long begin = measure ? System.nanoTime() : 0;
        if(changed){
            demandDirty = false;
            var keys = new LinkedHashSet<>(coverage.sections());
            keys.addAll(featherDemand.keySet());keys.addAll(motionDemand.keySet());keys.addAll(impactDemand.keySet());
            for (var entry : shaftDemand.entrySet()) {
                var shaft = entry.getKey();
                var mouth = shaft.mouth();
                double padShaft = shaft.radius() + 2;
                int low = Math.max(minStaticSection(level), (int) Math.floor(entry.getValue().bottom() / 16));
                int high = Math.min(maxStaticSection(level) - 1, (int) Math.floor((mouth.y + 1) / 16));
                for (int y = low; y <= high; y++)
                    for (int z = (int) Math.floor((mouth.z - padShaft) / 16); z <= Math.floor((mouth.z + padShaft) / 16); z++)
                        for (int x = (int) Math.floor((mouth.x - padShaft) / 16); x <= Math.floor((mouth.x + padShaft) / 16); x++)
                            keys.add(new Section(x,y,z));
            }
            activeDemand=keys;
        }
        List<Section> requested=new ArrayList<>(leases.update(activeDemand,tick));
        Vec3 eye=Minecraft.getInstance().player==null?center:Minecraft.getInstance().player.getEyePosition();
        // Prioritise nearby terrain without discarding any distant active demand.
        requested.sort(Comparator.comparingDouble(k->{double x=k.x()*16+8-eye.x,y=k.y()*16+8-eye.y,z=k.z()*16+8-eye.z;return x*x+y*y+z*z;}));
        cache.demand(new LinkedHashSet<>(requested));demandNanos = measure ? System.nanoTime()-begin : -1;
    }

    public static int minStaticSection(ClientLevel level) {
        if (level == null) return 0;
        return level.dimension() == com.iridium126.createmanaindustry.dimension.AllvrDimensions.ALLAY_LEVEL
                ? -com.iridium126.createmanaindustry.dimension.AllvrDimensionLimits.Y_BOUND >> 4 : level.getMinSection();
    }

    public static int maxStaticSection(ClientLevel level) {
        if (level == null) return 0;
        return level.dimension() == com.iridium126.createmanaindustry.dimension.AllvrDimensions.ALLAY_LEVEL
                ? (com.iridium126.createmanaindustry.dimension.AllvrDimensionLimits.Y_BOUND >> 4) + 1 : level.getMaxSection();
    }

    private static void bindStaticBounds(int program) {
        var level = current == null ? null : current.level;
        GpuUniforms.setIntUniform(program,"uStormMinStaticSection",minStaticSection(level));
        GpuUniforms.setIntUniform(program,"uStormMaxStaticSection",maxStaticSection(level));
    }
    private final StormCollisionCache.Source source=new StormCollisionCache.Source(){
        @SuppressWarnings("deprecation") public boolean loaded(Section key){return level.hasChunkAt(position.set(key.x()*16,key.y()*16,key.z()*16));}
        public Page snapshot(Section key,long revision){
            var shared=PackageCollisionRuntime.peekSnapshot(level,new PackageCollisionCache.Section(key.x(),key.y(),key.z()));
            if(shared!=null){
                if(shared.gpuEmpty())return new Page(revision,AIR,null);
                int[] bits=new int[WORDS];for(int i=0;i<4096;i++){
                    if((shared.flags(i)&PackageCollisionCache.UNSUPPORTED)!=0)return null;
                    if(shared.shapeEnd(i)>shared.shapeStart(i))bits[i>>>5]|=1<<(i&31);
                }return page(revision,bits);
            }
            if(level.dimension()==com.iridium126.createmanaindustry.dimension.AllvrDimensions.ALLAY_LEVEL&&!com.iridium126.createmanaindustry.dimension.AllvrDimensionLimits.isVanillaSection(key.y()))return null;
            var chunk=level.getChunkSource().getChunk(key.x(),key.z(),ChunkStatus.FULL,false);
            if(chunk!=null){int i=chunk.getSectionIndexFromSectionY(key.y());if(i<0||i>=chunk.getSections().length||chunk.getSections()[i].hasOnlyAir())return new Page(revision,AIR,null);}
            return null;
        }
        public boolean solid(Section key,int index){position.set(key.x()*16+(index&15),key.y()*16+(index>>>8),key.z()*16+((index>>>4)&15));return !level.getBlockState(position).getCollisionShape(level,position).isEmpty();}
    };
    private static int surfaceUploadBudget=131072;
    public static int surfaceUploadBudget(){return surfaceUploadBudget;}
    public static Page surfacePage(Section section){return current==null?null:current.cache.fresh(section);}
    public static long spatialVersion(){return current==null?-1:current.cache.version();}
    public static Object spatialSource(){return current==null?null:current.cache;}
    public static StormCollisionCache spatialCache(){return current==null?null:current.cache;}
    public static StormTerrainEdits.Snapshot terrainEdits(){return current==null?StormTerrainEdits.EMPTY:current.edits.nativeSnapshot();}
    public static StormMovingTerrain.Snapshot movingTerrain(){return current==null?StormMovingTerrain.EMPTY:current.moving;}
    public static void movingBlockChanged(ClientLevel level,UUID id,BlockPos position){
        if(current!=null&&current.level==level&&current.sable!=null)current.sable.changed(id,position);
    }
    private long captureMoving(){
        if(sable==null)return 1_000_000;
        long start=System.nanoTime();
        moving=sable.sample(movingDemand,level.getGameTime(),400_000);
        return Math.max(300_000,1_000_000-(System.nanoTime()-start));
    }
    private void prepareMoving(){
        long tick=level.getGameTime();
        glMovingAdvance=glMovingTick!=tick;
        glMovingTick=tick;
        if(wasMoving!=moving.active()){movingRevision++;wasMoving=moving.active();}
        if(!moving.active()||moving==movingUploaded)return;
        if(movingBuffer==0){
            movingBuffer=GL45.glCreateBuffers();
            GL45.glNamedBufferData(movingBuffer,4L*STORM_MOVING_WORDS,GL15.GL_DYNAMIC_DRAW);
            movingTexture=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            GL45.glTextureBuffer(movingTexture,GL30.GL_R32UI,movingBuffer);
        }
        var patches=moving.changesFrom(movingUploaded).patches();
        if(patches.stream().anyMatch(patch->patch.offset()>=STORM_MOVING_POSE_WORDS))movingRevision++;
        for(var patch:patches)patch.upload(movingBuffer);
        movingUploaded=moving;
    }
    private static void bindMoving(int program){
        bindStaticBounds(program);
        boolean enabled=current!=null&&current.error.isEmpty()&&current.moving.active()&&current.movingTexture!=0;
        GpuUniforms.setIntUniform(program,"uStormMovingOn",enabled?1:0);
        if(current!=null&&current.movingRevision!=0)GpuUniforms.uniform1ui(program,GpuUniforms.loc(program,"uStormCollisionRevision"),
                (int)Math.max(0,current.gpu.revision())+current.movingRevision);
        if(!enabled)return;
        GpuUniforms.setIntUniform(program,"uStormMovingAdvance",current.glMovingAdvance?1:0);
        GpuBindings.texture(SAMPLER_STORM_MOVING,GL31.GL_TEXTURE_BUFFER,current.movingTexture);
    }
    public static void acceptBlast(ClientboundStormBlastPacket packet){
        if(current==null||!packet.identity().equals(AllayStormRuntime.INSTANCE.identity()))return;
        current.applyBlockChanges();
        current.edits.accept(packet,current.cache);
    }
    public static void bindEdits(int program){
        if(current!=null)current.edits.bind(program,Math.max(0,current.gpu.revision()));
        else com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setIntUniform(program,"uStormTerrainEdited",0);
    }
    public static Map<Section,Page> spatialPages(){return current==null?Map.of():current.cache.ready();}
    public static void captureForNativeTick(){
        if(current!=null){
            current.applyBlockChanges();
            current.cache.capture(current.source,current.captureMoving());
            current.nativeCaptureTick=current.level.getGameTime();
        }
    }
    public static void prepare(int program){
        long surfaceBegin=StormSurfaceCapture.enabled()?System.nanoTime():0;surfaceUploadBudget=131072;
        if(current==null){GpuUniforms.setIntUniform(program,"uStormCollisionEnabled",0);bindMoving(program);StormSurfaceCapture.captureRemaining(1_000_000);return;}
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(program,com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(program,"uStormCollisionEnabled"),1);
        if(!current.error.isEmpty()){
            bindCurrent(program);
            StormSurfaceCapture.captureRemaining(1_000_000);
            return;
        }
        try{
            current.applyBlockChanges();
            if(current.nativeCaptureTick!=current.level.getGameTime())current.cache.capture(current.source,current.captureMoving());
            current.prepareMoving();
            if(current.gpuCursor==null)current.gpuCursor=current.cache.cursor();
            var changes=current.gpuCursor.poll();if(changes!=null)current.gpu.offer(changes);
            if(surfaceBegin!=0)StormSurfaceCapture.captureRemaining(Math.max(0,1_000_000-(System.nanoTime()-surfaceBegin)));
            long before=current.gpu.uploaded();current.gpu.pump(131072,500_000);surfaceUploadBudget=(int)Math.max(0,131072-(current.gpu.uploaded()-before));current.gpu.bind(program);
            bindMoving(program);
            current.edits.retire(current.cache,current.gpu::published);
            current.edits.prepare();
            bindEdits(program);
        }catch(RuntimeException|LinkageError failure){
            if(current.error.isEmpty())com.iridium126.createmanaindustry.CreateManaIndustry.LOGGER.error(CMILog.STORM + "Storm collision resource unavailable",failure);
            current.error=failure.toString();
            bindCurrent(program);
        }
    }
    /** Reuse this frame's immutable publication without a second capture budget. */
    public static void bindCurrent(int program){
        boolean available=current!=null&&current.error.isEmpty();
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(program,com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(program,"uStormCollisionEnabled"),current==null?0:1);
        if(!available)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1i(program,com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(program,"uStormCollisionOn"),0);
        if(available)current.gpu.bind(program);
        if(available)bindEdits(program);
        else GpuUniforms.setIntUniform(program,"uStormTerrainEdited",0);
        bindMoving(program);
    }
    /** Impact only samples stationary terrain and the existing edit overlay. */
    public static long impactRevision() {
        if (current == null || !current.error.isEmpty()) return -1;
        return current.gpu.revision() << 32 ^ (current.edits.publishedRevision() & 0xffffffffL);
    }

    public static void bindImpact(int program){
        bindStaticBounds(program);
        boolean available=current!=null&&current.error.isEmpty();
        if(available) {
            current.gpu.bind(program);
            bindEdits(program);
        } else {
            GpuUniforms.setIntUniform(program,"uStormCollisionOn",0);
            GpuUniforms.setIntUniform(program,"uStormTerrainEdited",0);
        }
        GpuUniforms.setIntUniform(program,"uStormMovingOn",0);
    }
    /** Existing immutable publication, without capture, demand or transfer. */
    public static StormCollisionGpu publication(){return current!=null&&current.error.isEmpty()?current.gpu:null;}
    public static boolean active(){return current!=null;}
    public static void submitted(){if(current!=null)current.gpu.submitted();}
    public static String status(){return current==null?"storm collision idle":current.cache.stats()+" demandMs="+(current.demandNanos<0?"off":current.demandNanos/1e6)+" "+current.gpu.stats()+" error="+current.error;}
    public static String profilingReport(){return current==null?"":"Storm collision: "+(current.demandNanos<0?"demand=off; ":String.format(java.util.Locale.ROOT,"demand=%.3f ms; ",current.demandNanos/1e6))
            +current.cache.profilingReport()+"\nStorm collision GPU: "+current.gpu.profilingReport()+(current.error.isEmpty()?"":"; error="+current.error);}
    public static void blockChanged(ClientLevel level,BlockPos pos){
        RenderTerrain.blockChanged(level,pos);StormSurfaceCapture.blockChanged(level,pos);FeatherSupportGpu.INSTANCE.blockChanged(level,pos);
        if(current==null||current.level!=level)return;
        current.queueBlockChange(pos);
    }
    private void queueBlockChange(BlockPos pos) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        // Each section retains only the cells touched by the block's one-cell shape neighbourhood.
        for (int sx = (x - 1) >> 4; sx <= (x + 1) >> 4; sx++) {
            for (int sy = (y - 1) >> 4; sy <= (y + 1) >> 4; sy++) {
                for (int sz = (z - 1) >> 4; sz <= (z + 1) >> 4; sz++) {
                    var key = new Section(sx, sy, sz);
                    if (!cache.requested(key)) continue;
                    var changes = blockChanges.computeIfAbsent(key, unused -> new CellChanges());
                    int minX = Math.max(0, x - 1 - sx * 16), maxX = Math.min(15, x + 1 - sx * 16);
                    int minY = Math.max(0, y - 1 - sy * 16), maxY = Math.min(15, y + 1 - sy * 16);
                    int minZ = Math.max(0, z - 1 - sz * 16), maxZ = Math.min(15, z + 1 - sz * 16);
                    for (int ly = minY; ly <= maxY; ly++) for (int lz = minZ; lz <= maxZ; lz++) {
                        int row = (ly << 8) | (lz << 4);
                        changes.affected.set(row + minX, row + maxX + 1);
                    }
                    if (sx == x >> 4 && sy == y >> 4 && sz == z >> 4)
                        changes.written.set(ClientboundStormBlastPacket.pack(pos));
                }
            }
        }
    }
    private void applyBlockChanges() {
        if (blockChanges.isEmpty()) return;
        blockChanges.forEach((key, changes) -> {
            if (!cache.requested(key)) return;
            if (!source.loaded(key)) {
                cache.unavailable(key);
                edits.forget(key);
                return;
            }
            var base = cache.get(key);
            boolean refresh = base == null;
            if (base != null) {
                for (int cell = changes.affected.nextSetBit(0); cell >= 0; cell = changes.affected.nextSetBit(cell + 1)) {
                    boolean solid = source.solid(key, cell);
                    refresh |= edits.observe(key, cell, solid, base.solid(cell), changes.written.get(cell));
                }
            }
            if (refresh) cache.refresh(key);
        });
        blockChanges.clear();
    }
    public static void cubeChanged(long packed){
        RenderTerrain.cubeChanged(packed);
        var cube=com.iridium126.createmanaindustry.dimension.cube.AllvrCubePos.fromLong(packed);
        int size=com.iridium126.createmanaindustry.dimension.cube.AllvrCoords.DIAMETER_IN_BLOCKS,n=size/16;
        StormSurfaceCapture.cubeChanged(cube.getX()*size,cube.getZ()*size,size);
        FeatherSupportGpu.INSTANCE.cubeChanged(Minecraft.getInstance().level,cube.getX()*n,cube.getY()*n,cube.getZ()*n,n);
        if(current==null)return;
        for(int x=0;x<n;x++)for(int y=0;y<n;y++)for(int z=0;z<n;z++){
            var key=new Section(cube.getX()*n+x,cube.getY()*n+y,cube.getZ()*n+z);
            current.cache.unavailable(key);
            current.edits.forget(key);
            current.blockChanges.remove(key);
        }
    }
    @SubscribeEvent public static void loaded(ChunkEvent.Load event){changed(event);}
    @SubscribeEvent public static void unloaded(ChunkEvent.Unload event){changed(event);}
    private static void changed(ChunkEvent event){if(event.getLevel() instanceof ClientLevel level){var p=event.getChunk().getPos();RenderTerrain.chunkChanged(level,p.x,p.z);StormSurfaceCapture.changed(level,p.x,p.z);FeatherSupportGpu.INSTANCE.chunkChanged(level,p.x,p.z);}if(current!=null&&event.getLevel()==current.level){var pos=event.getChunk().getPos();current.cache.dirtyColumn(pos.x,pos.z);current.edits.forgetColumn(pos.x,pos.z);current.blockChanges.keySet().removeIf(key->key.x()==pos.x&&key.z()==pos.z);}}
    public static void reset(){if(current!=null){current.close();current=null;}}
    @Override public void close(){
        edits.close();gpu.close();
        if(movingTexture!=0)GpuObjectNames.deleteTexture(movingTexture);
        if(movingBuffer!=0)GpuBufferNames.delete(movingBuffer);
    }
}
