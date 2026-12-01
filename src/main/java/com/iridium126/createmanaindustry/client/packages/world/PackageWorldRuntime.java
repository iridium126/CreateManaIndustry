package com.iridium126.createmanaindustry.client.packages.world;
import com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry;
import com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState;
import com.iridium126.createmanaindustry.client.packages.authority.PackageAuthorityClient;
import com.iridium126.createmanaindustry.client.packages.authority.PackageChainAcquisitionGpu;
import com.iridium126.createmanaindustry.client.packages.authority.PackageChainClientOwnership;
import com.iridium126.createmanaindustry.client.packages.authority.PackageChainEventChannel;
import com.iridium126.createmanaindustry.client.packages.authority.PackageChainInteractionClient;
import com.iridium126.createmanaindustry.client.packages.authority.PackageClientInputs;
import com.iridium126.createmanaindustry.client.packages.authority.PackageFreeAcquisitionGpu;
import com.iridium126.createmanaindustry.client.packages.authority.PackageFreeInteractionClient;
import com.iridium126.createmanaindustry.client.packages.authority.PackageFreePickQueue;
import com.iridium126.createmanaindustry.client.packages.authority.PackageTransitionInbox;
import com.iridium126.createmanaindustry.client.packages.simulation.PackageChainFrameScene;
import com.iridium126.createmanaindustry.client.packages.simulation.PackageChainTrackGpu;
import com.iridium126.createmanaindustry.client.packages.simulation.PackageForceGpu;
import com.iridium126.createmanaindustry.client.packages.simulation.PackageMixedPhysicsGpu;
import com.iridium126.createmanaindustry.client.packages.simulation.PackagePhysicsGpu;
import com.iridium126.createmanaindustry.client.packages.simulation.PackageSimulationClock;

import com.iridium126.createmanaindustry.client.packages.render.PackageModelCache;
import com.iridium126.createmanaindustry.client.packages.render.PackagePoolGpu;
import com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageChainCheckpointGpu;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageCpuDiagnostics;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageDeltaGpu;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageEnvironmentGpu;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageEnvironmentUplink;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageFreezeDiagnosticsGpu;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageLightClient;
import com.iridium126.createmanaindustry.client.packages.feedback.PackageLightObserverClient;
import com.iridium126.createmanaindustry.client.packages.feedback.PackagePoseQueryGpu;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.PackageRegion;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackagePacket;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundPackagePacket;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainPackagePacket;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainPackagePacket;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ServerboundChainInteractionPacket;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundChainInteractionPacket;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/** Engine-owned world resources. Network dispatch queues transitions; GL mutations, physics and
 * publication all run inside the engine boundary. Closing never waits for a worker or fence. */
@EventBusSubscriber(modid=CreateManaIndustry.MODID,value=Dist.CLIENT)
public final class PackageWorldRuntime {
    private static final int MAX_REGIONS=8,MAX_QUEUED=1024,PACKETS_PER_FRAME=64;
    private static PackageWorldRuntime current;
    private final PackageTransitionInbox packets=new PackageTransitionInbox();
    private final ArrayDeque<ClientboundChainPackagePacket> chainPackets=new ArrayDeque<>();
    private final Map<PackageRegion,PackageFreeAcquisitionGpu> regions=new HashMap<>();
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<PackageFreeAcquisitionGpu> environmentOwners=new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    private final PackageEnvironmentUplink environmentUplink=new PackageEnvironmentUplink(MAX_REGIONS,packet->PacketDistributor.sendToServer(packet));
    private final com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry prepareTiming=new com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry();
    public static void profiling(boolean enabled){if(current!=null)current.prepareTiming.configure(enabled,enabled);}
    public static String profilingReport(){return current==null||current.prepareTiming.cpuSamples()==0?"":"Package prepare: "+current.prepareTiming.report();}
    public static String profilingSummary(){return current==null||current.prepareTiming.cpuSamples()==0?"":"Package prepare: "+current.prepareTiming.summary();}
    private final PackageSimulationClock clock=new PackageSimulationClock();
    private final PackagePrefetchSchedule prefetchSchedule=new PackagePrefetchSchedule();
    private final PackageSimulationClock chainClock=new PackageSimulationClock();
    private ClientLevel level;
    private Object shaderBoundary;
    private PackageMixedPhysicsGpu physics;
    private PackageWorldPrefetchGpu worldPrefetch;
    private PackageFreezeDiagnosticsGpu freezeDiagnostics;
    private long nextFreezeSummary;
    private int lastFrozen;
    private PackageForceClient forceCapture;
    private PackageForceGpu forceGpu;
    private PackageLightObserverClient lightObservers;
    private static final java.util.concurrent.atomic.AtomicLong resourceEpochs=new java.util.concurrent.atomic.AtomicLong(0x6000000000000000L);
    private PackagePoolGpu pool;
    private PackageChainTrackGpu chainTracks;
    private PackageChainFrameScene chainFrames;
    private PackageChainEventChannel chainChannel;
    private PackageChainAcquisitionGpu chainAcquisition;
    private PackagePoseQueryGpu chainQueries;
    private PackageChainCheckpointGpu chainCheckpoints;
    private PackageFreeInteractionClient freeInteraction;
    private long checkpointVersion=-1;
    private int checkpointCount=-1;
    private PackageChainInteractionClient chainInteraction;
    private long renderFrame;
    private record ChainLightProbe(BlockPos block,net.minecraft.world.phys.AABB bounds) {}
    private final java.util.function.LongConsumer captureChainInput=generation->{if(chainInteraction!=null)chainInteraction.committed(generation);};
    private final java.util.function.Consumer<PackageCollisionCache.Section> requestLight=section->{
        if(!PackageCollisionRuntime.forLevel(level).requestLightSection(section))throw new IllegalStateException("Package light coverage capacity exhausted");
    };
    private final java.util.function.Consumer<PackageCollisionCache.Section> requestCollision=section->{
        if(level!=null)PackageCollisionRuntime.forLevel(level).requestCollisionSection(section);
    };
    private final PackageCollisionRequests.Usage collisionUsage=new PackageCollisionRequests.Usage() {
        @Override public void begin(long tableVersion) {
            if(level!=null)PackageCollisionRuntime.forLevel(level).beginPackageUsage(tableVersion);
        }
        @Override public void row(long tableVersion,int row) {
            if(level!=null)PackageCollisionRuntime.forLevel(level).touchPackageUsage(tableVersion,row);
        }
    };
    private Map<ResourceLocation,PackageModelCache.Style> styles=Map.of();
    private double ox,oy,oz;
    private long heartbeatTick=Long.MIN_VALUE,retryAfter;
    private String failure,status="off";
    private String waitingInput="none";
    private int statusRegions=-1,statusBodies=-1,statusActive=-1;
    private float interpolation=1;
    private boolean freeDisplayClock,chainDisplayClock;

    /** False means the caller must explicitly refuse the offered ownership. */
    public static boolean enqueue(ClientboundPackagePacket packet) {
        var runtime=current;
        if(runtime==null || runtime.failure!=null || runtime.level!=Minecraft.getInstance().level
                || !runtime.level.dimension().location().equals(packet.dimension()))return false;
        return runtime.packets.offer(packet);
    }
    public static boolean enqueueChain(ClientboundChainPackagePacket packet) {
        var runtime=current;
        if(runtime==null || runtime.failure!=null || runtime.level!=Minecraft.getInstance().level
                || runtime.physics.chainCapacity()==0)return false;
        if(runtime.chainPackets.size()>=MAX_QUEUED){runtime.failure="Chain package transition queue exhausted";return false;}
        runtime.chainPackets.addLast(packet);return true;
    }
    /** Engine success hook also runs when there are no free-package regions. */
    public static void committedChain(long generation) {
        var runtime=current;if(runtime==null || runtime.failure!=null)return;
        if(runtime.lightObservers!=null)runtime.lightObservers.committed(generation);
        if(runtime.freeInteraction!=null)runtime.freeInteraction.committed(generation,runtime.interpolation);
        if(runtime.chainAcquisition==null)return;
        runtime.chainAcquisition.committed(generation,runtime.captureChainInput);
        runtime.chainAcquisition.captureCommitted(generation);
        long version=runtime.physics.chainPublicationVersion();int count=runtime.pool.admissionCount();
        if((runtime.chainAcquisition.simulationCount()>0 || PackageChainClientOwnership.INSTANCE.ownedCount()>0)
                && (version!=runtime.checkpointVersion || count!=runtime.checkpointCount)
                && runtime.chainCheckpoints.capture(PackagePoseQueryGpu.Input.of(runtime.physics,runtime.pool),generation)) {
            runtime.checkpointVersion=version;runtime.checkpointCount=count;
        }
    }
    public static boolean chainUse(){var runtime=current;return runtime!=null && runtime.failure==null && runtime.chainInteraction!=null && runtime.chainInteraction.onUse();}
    public static boolean freeInputReady(){var r=current;return r!=null&&r.failure==null&&r.freeInteraction!=null&&PackageAuthorityClient.activePackages()>0;}
    public static boolean freeUse(){var r=current;if(r!=null&&r.failure==null&&r.freeInteraction!=null&&r.freeInteraction.onInput(PackageFreePickQueue.Action.USE))return true;return PackageLightClient.input(false);}
    public static boolean freeAttack(){var r=current;if(r!=null&&r.failure==null&&r.freeInteraction!=null&&r.freeInteraction.onInput(PackageFreePickQueue.Action.ATTACK))return true;return PackageLightClient.input(true);}
    public static boolean freeInputPending(){var r=current;return r!=null&&r.freeInteraction!=null&&r.freeInteraction.pending();}
    public static boolean forceReady(){var r=current;return r!=null&&r.forceCapture!=null&&r.forceCapture.ready();}
    public static void chainInteraction(ClientboundChainInteractionPacket packet){var runtime=current;if(runtime!=null && runtime.chainInteraction!=null)runtime.chainInteraction.acknowledge(packet);}
    public static String status(){var runtime=current;return runtime==null?"off":runtime.status
            +(runtime.chainInteraction==null?"":"; pickup ACK round trip="+runtime.chainInteraction.networkNanos()/1_000_000.0+"ms")
            +(runtime.pool==null?"":"; light "+runtime.pool.lightFeedbackReport())
            +(runtime.chainCheckpoints==null?"":"; chain checkpoint bytes="+runtime.chainCheckpoints.readbackBytes()+", pending="+runtime.chainCheckpoints.pending()
                    +", skipped="+runtime.chainCheckpoints.skipped()+", latency="+runtime.chainCheckpoints.lastLatencyNanos()/1_000_000.0+"ms")
            +(runtime.worldPrefetch==null?"":"; "+runtime.worldPrefetch.stats())
            +(runtime.forceGpu==null?"":"; force upload bytes="+runtime.forceGpu.uploadedBytes());}
    public float interpolation(){return interpolation;}
    public float displayInterpolation(long now){
        if(freeDisplayClock)return clock.displayInterpolation(now);
        return chainDisplayClock?chainClock.displayInterpolation(now):interpolation;
    }
    public float displayChainInterpolation(long now){
        return chainDisplayClock?chainClock.displayInterpolation(now):Float.NaN;
    }
    /** The master switch can prevent the engine from submitting any more frames. Revoke its
     * claims here too, so disabling rendering cannot leave invisible retained Create entities. */
    @SubscribeEvent(priority=net.neoforged.bus.api.EventPriority.LOWEST) public static void tick(ClientTickEvent.Post event) {
        var runtime=current;if(runtime==null)return;
        var mc=Minecraft.getInstance();
        if(mc.level!=runtime.level || mc.getConnection()==null || !ClientConfig.particleEnabled
                || !ClientConfig.packageGpuAuthority || (dev.engine_room.flywheel.lib.util.ShadersModHelper.isShaderPackInUse()
                && (!CreateManaIndustry.IRIS_ACTIVE || !ClientConfig.shaderPackIntegration
                    || com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.terminalFailure())))
            PackageAuthorityClient.closeAll("Package runtime disabled or world/render boundary changed",true);
        if(current==runtime && runtime.chainInteraction!=null)runtime.chainInteraction.tick();
        if(current==runtime && runtime.freeInteraction!=null)runtime.freeInteraction.tick();
        if(current==runtime && runtime.forceCapture!=null && !mc.isPaused()) {
            try{runtime.forceCapture.prepare(runtime.ox,runtime.oy,runtime.oz,PackageCollisionRuntime.forLevel(runtime.level).forceRegions(runtime.regions.keySet()));}
            catch(RuntimeException | LinkageError error){runtime.failure="Package force tick capture failed: "+error.getMessage();}
        }
    }

    /** Called after collision uploads, before package pool staging. Return value invalidates the
     * particle engine's GL binding cache, including on shutdown or failed initialization. */
    public boolean prepare(Supplier<PackagePoolGpu> poolFactory,Function<String,String> sources,boolean preview) {
        if (!ClientConfig.packageGpuAuthority && physics == null) return false;
        RenderSystem.assertOnRenderThread();
        long runtimeProfiling=PackageCpuDiagnostics.begin(PackageCpuDiagnostics.Phase.PREPARE);
        boolean measure=com.iridium126.createmanaindustry.client.particles.engine.ParticleDiagnostics.INSTANCE.enabled();
        if(measure)prepareTiming.poll();prepareTiming.begin(measure);
        try {
        var mc=Minecraft.getInstance();var connection=mc.getConnection();long now=System.nanoTime();
        Object nextShaderBoundary=CreateManaIndustry.IRIS_ACTIVE
                ? com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.pipelineBoundary() : null;
        // Package physics/storage are independent of an Iris pipeline object. The draw hook
        // recompiles its pipeline-bound program; replacing that program must not revoke every lease.
        if(physics!=null && shaderBoundary!=nextShaderBoundary)shaderBoundary=nextShaderBoundary;
        boolean shaderPack=dev.engine_room.flywheel.lib.util.ShadersModHelper.isShaderPackInUse();
        boolean shaderReady=!shaderPack || (CreateManaIndustry.IRIS_ACTIVE
                && com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.prepare());
        boolean enabled=ClientConfig.particleEnabled && ClientConfig.packageGpuAuthority && !preview && mc.level!=null && mc.player!=null
                && connection!=null && connection.hasChannel(ServerboundPackagePacket.TYPE)
                && (!shaderPack || (CreateManaIndustry.IRIS_ACTIVE && ClientConfig.shaderPackIntegration));
        if(physics!=null && (!enabled || level!=mc.level || failure!=null)) {
            PackageAuthorityClient.closeAll(failure==null?"Package runtime world/render boundary changed":failure,true);
            return true;
        }
        if(!enabled || now<retryAfter || physics==null&&!shaderReady)return false;
        try {
            if(physics==null)initialize(mc.level,poolFactory,sources);
            long pollProfiling=PackageCpuDiagnostics.begin(PackageCpuDiagnostics.Phase.POLL);
            try {
            pollFreezeDiagnostics();
            renderFrame=Math.incrementExact(renderFrame);
            if(chainFrames!=null)chainFrames.beginFrame(renderFrame);
            if(!regions.isEmpty()||!packets.isEmpty()||PackageAuthorityClient.activePackages()>0){
                if(forceCapture==null){forceCapture=new PackageForceClient(level);forceGpu=new PackageForceGpu();}
                forceCapture.prepare(ox,oy,oz,PackageCollisionRuntime.forLevel(level).forceRegions(regions.keySet()));
            }
            if(freeInteraction!=null)freeInteraction.prepare();
            if(chainCheckpoints!=null) {
                chainCheckpoints.poll();
            }
            if(physics.environment()!=null){
            long feedbackProfiling=PackageCpuDiagnostics.begin(PackageCpuDiagnostics.Phase.FEEDBACK);
            try {physics.environment().poll(bytes->{
                int body=bytes.getInt(52);long id=bytes.getLong(0),generation=bytes.getLong(8),lease=bytes.getLong(16);
                int index=bytes.getInt(40)-1;long revision=bytes.getLong(56);
                var owner=environmentOwners.get(body);
                ClientboundPackagePacket offer=owner==null?null:owner.environmentOffer(body,id,generation,lease,index,revision);
                if(offer!=null){
                    environmentUplink.append(bytes,(int)ox,(int)oy,(int)oz,offer.region(),offer.epoch(),offer.regionRevision());
                }
            });environmentUplink.flush();}finally{environmentUplink.clear();PackageCpuDiagnostics.end(PackageCpuDiagnostics.Phase.FEEDBACK,feedbackProfiling);}
            }
            pool.pollLightRequests(requestLight);
            if(worldPrefetch!=null)worldPrefetch.poll(requestCollision,collisionUsage);
            // Lightweight observer streams prepare baselines and
            // retirement before authority acquisition can use the same shared reservation.
            if(lightObservers!=null)lightObservers.prepare(System.nanoTime());
            }finally{PackageCpuDiagnostics.end(PackageCpuDiagnostics.Phase.POLL,pollProfiling);}
            if(failure!=null)throw new IllegalStateException(failure);
            if(!drain(sources))return true;
            if(!drainChains(sources))return true;
            // An OFFER may add interest within this frame. An empty/old-region capture cannot
            // authorize acquisition; invalidate it and retry before pumping readiness.
            if(forceCapture!=null)forceCapture.prepare(ox,oy,oz,PackageCollisionRuntime.forLevel(level).forceRegions(regions.keySet()));
            if(chainAcquisition!=null) {
                var nativeOwnership=PackageChainClientOwnership.INSTANCE;nativeOwnership.prepare();
                chainAcquisition.pump(64,this::chainCovered);nativeOwnership.publishRenderMembership();chainChannel.pump(256);
                if(failure!=null)throw new IllegalStateException(failure);
            }
            PackageAuthorityClient.pump();
            // A channel failure closes all resources synchronously. Do not step or publish them.
            if(physics==null)return true;
            int freeActive=PackageAuthorityClient.activePackages(),chainActive=chainAcquisition==null?0:chainAcquisition.simulationCount();
            if(freeActive==0)PackageCollisionRuntime.releasePackageUsage(level);
            int active=freeActive+chainActive;
            if(freeActive==0){clock.reset();prefetchSchedule.reset();}
            if(chainActive==0)chainClock.reset();
            // Coverage discovery uses the current resident atlas, independently of
            // whether the next immutable physics tick is ready. Historical views
            // intentionally omit later requests and must not drive cache demand.
            if(freeActive>0&&worldPrefetch!=null){
                try(var world=PackageCollisionRuntime.forLevel(level).view((int)(ox/16),(int)(oy/16),(int)(oz/16))){
                    long prefetchNow=System.nanoTime(),poseVersion=physics.freeStateVersion(),worldVersion=world.version(),inputVersion=PackageClientInputs.current(level).last();
                    if(prefetchSchedule.due(prefetchNow,poseVersion,worldVersion,inputVersion)
                            &&worldPrefetch.capture(physics.freeStateBuffer(),physics.freeCount(),.5f,.05f,world))
                        prefetchSchedule.submitted(prefetchNow,poseVersion,worldVersion,inputVersion);
                }
            }
            // Initialization and acquisition can be expensive. Start an acquired body's clock
            // here, rather than charging work done before it owned any simulation time.
            long availableInput=PackageClientInputs.current(level).last();
            double rate=level.tickRateManager().tickrate();
            if(physics.environment()!=null)physics.environment().tickRate(rate);
            // Shader program availability controls how packages are drawn, not whether their
            // already-authoritative physics can advance. Iris may spend seconds rebuilding a
            // pipeline; pausing the simulation clock for that render-only work creates an
            // artificial history gap even though physics inputs keep being captured.
            long simulationNow=System.nanoTime();boolean paused=mc.isPaused()||!level.tickRateManager().runsNormally();int captureSteps=(int)Math.ceil(Math.max(1,rate/20));
            if(freeActive>0)clock.sample(simulationNow,availableInput,paused,rate,captureSteps);
            if(chainActive>0)chainClock.sample(simulationNow,availableInput,paused,rate,captureSteps);
            String previousWaitingInput=waitingInput;waitingInput="none";
            for(int substep=0;freeActive>0&&substep<clock.stepsPerFrame()&&clock.due(availableInput);substep++){
                long tick=clock.nextTick();var collision=PackageCollisionRuntime.forLevel(level);
                if(!forceCapture.ready(tick)){waitingInput=forceCapture.contains(tick)?"force worker":"force history";break;}
                if(!collision.hasMovingHistory(tick)||!collision.hasStaticHistory(tick)){waitingInput="collision history";break;}
                long viewProfiling=PackageCpuDiagnostics.begin(PackageCpuDiagnostics.Phase.VIEW);
                try(var world=collision.historicalView(tick,(int)(ox/16),(int)(oy/16),(int)(oz/16));
                    var moving=collision.movingView(tick,(int)(ox/16),(int)(oy/16),(int)(oz/16))){
                    if(!world.ready()||!moving.ready()){waitingInput=!world.ready()?"static geometry/version":"moving pose bank";break;}
                    try(var forces=forceGpu.tryView(forceCapture.snapshot(tick),tick,forceCapture.snapshotIdentity(tick))){
                        if(forces==null){waitingInput="force upload bank";break;}
                        PackageCpuDiagnostics.end(PackageCpuDiagnostics.Phase.VIEW,viewProfiling);viewProfiling=0;
                        long solverProfiling=PackageCpuDiagnostics.begin(PackageCpuDiagnostics.Phase.SOLVER);
                        try {physics.applyFreeForces(forces,.05f,world);
                        physics.stepFreeMoving(world,PackagePhysicsGpu.ITERATIONS,moving.views());}
                        finally{PackageCpuDiagnostics.end(PackageCpuDiagnostics.Phase.SOLVER,solverProfiling);}
                        PackageCpuDiagnostics.step(moving.views().size());
                    }
                }
                finally{PackageCpuDiagnostics.end(PackageCpuDiagnostics.Phase.VIEW,viewProfiling);}
                clock.commit(tick);forceCapture.consumed(tick);collision.staticGeometryConsumed(tick);
            }
            if(clock.historyGap()){
                CreateManaIndustry.LOGGER.info(CMILog.PACKAGES + "input gap next={} available={} worldTime={} rate={} step={} frameMs={} previousWaiting={}",clock.nextTick(),availableInput,level.getGameTime(),rate,clock.step(),clock.lastElapsedNanos()/1_000_000.0,previousWaitingInput);
                // Keep the last confirmed GPU state and its lease. Old collision/force history
                // cannot be replayed after a render stall, so establish a fresh input baseline
                // and resume only on a subsequently captured tick. Never revoke every region.
                clock.rebase(System.nanoTime(),availableInput);
            }
            // Free-scene readiness must never gate the independent track domain.
            for(int substep=0;chainActive>0&&substep<chainClock.stepsPerFrame()&&chainClock.due(availableInput);substep++){
                long tick=chainClock.nextTick();physics.stepChains(.05f,chainTracks);chainClock.commit(tick);
            }
            if(chainClock.historyGap())chainClock.rebase(simulationNow,availableInput);
            if(physics.environment()!=null)physics.environment().capture(physics.freeCount());
            captureFreezeDiagnostics();
            long publishProfiling=PackageCpuDiagnostics.begin(PackageCpuDiagnostics.Phase.PUBLISH);
            try{physics.publish();physics.source(pool,(float)ox,(float)oy,(float)oz);}
            finally{PackageCpuDiagnostics.end(PackageCpuDiagnostics.Phase.PUBLISH,publishProfiling);}
            PackageCpuDiagnostics.context(physics.freeLiveCount(),physics.freeCount(),waitingInput);
            if(chainFrames!=null)chainFrames.prepare(pool);
            pool.lightSource(PackageCollisionRuntime.forLevel(level).lightGpu());
            interpolation=freeActive>0?clock.interpolation():chainClock.interpolation();
            freeDisplayClock=freeActive>0;chainDisplayClock=chainActive>0;
            pool.chainInterpolation(chainActive>0?chainClock.interpolation():Float.NaN);
            if(!mc.isPaused() && heartbeatTick!=level.getGameTime()) {
                heartbeatTick=level.getGameTime();
                for(var acquisition:regions.values())PacketDistributor.sendToServer(new ServerboundPackagePacket(
                        ServerboundPackagePacket.HEARTBEAT,0,acquisition.region(),acquisition.epoch(),0,null,0,0,0,new byte[0]));
                if(chainAcquisition!=null)PacketDistributor.sendToServer(new ServerboundChainPackagePacket(
                        ServerboundChainPackagePacket.HEARTBEAT,chainAcquisition.epoch(),0,null,0,0,0,0,new byte[0]));
            }
            int observerActive=lightObservers==null?0:lightObservers.active();
            if(statusRegions!=regions.size() || statusBodies!=physics.freeCount()+physics.chainCount()+physics.observerCount() || statusActive!=active+observerActive) {
                statusRegions=regions.size();statusBodies=physics.freeCount()+physics.chainCount()+physics.observerCount();statusActive=active+observerActive;
                status="free ready; physics backend=OpenGL compute; regions="+statusRegions+"; body indices="+statusBodies+"; active="+statusActive
                        +"; chains="+(chainAcquisition==null?"interaction/checkpoint readiness pending":chainAcquisition.activeCount())+"; lightweight observers="+observerActive;
            }
            return true;
        }catch(RuntimeException | LinkageError error) {
            CreateManaIndustry.LOGGER.error(CMILog.PACKAGES + "world runtime failed; releasing GPU ownership",error);
            failure="Package world runtime failed: "+error.getMessage();
            PackageAuthorityClient.closeAll(failure,true);
            // Initialization can fail before the runtime has been attached globally.
            dispose(failure);return true;
        }
        }finally{packets.measureQueue();prepareTiming.end();PackageCpuDiagnostics.end(PackageCpuDiagnostics.Phase.PREPARE,runtimeProfiling);}
    }
    private void initialize(ClientLevel nextLevel,Supplier<PackagePoolGpu> poolFactory,Function<String,String> sources) {
        var baked=PackageModelCache.bake();
        if(baked.styles().isEmpty())throw new IllegalStateException("No compatible Create package meshes");
        pool=java.util.Objects.requireNonNull(poolFactory.get(),"Package pool unavailable");
        if(pool.metadataCount()!=0)throw new IllegalStateException("Package pool belongs to another runtime");
        // Chain state reserves no extra generic particle slots. Chain acquisition is attached separately.
        int capacity=Math.min(131072,pool.capacity());
        boolean chainProtocol=Minecraft.getInstance().getConnection().hasChannel(ServerboundChainPackagePacket.TYPE)
                && Minecraft.getInstance().getConnection().hasChannel(ClientboundChainPackagePacket.TYPE)
                && Minecraft.getInstance().getConnection().hasChannel(ServerboundChainInteractionPacket.TYPE)
                && Minecraft.getInstance().getConnection().hasChannel(ClientboundChainInteractionPacket.TYPE);
        baked.upload(pool);styles=baked.styles();level=nextLevel;
        shaderBoundary=CreateManaIndustry.IRIS_ACTIVE
                ? com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.pipelineBoundary() : null;
        var position=Minecraft.getInstance().player.position();
        ox=Math.floor(position.x/16)*16;oy=Math.floor(position.y/16)*16;oz=Math.floor(position.z/16)*16;
        physics=new PackageMixedPhysicsGpu(capacity,chainProtocol?capacity:0,capacity,2,sources);
        physics.enableEnvironment(sources);
        physics.climbingBounds(net.neoforged.neoforge.common.NeoForgeConfig.SERVER.fullBoundingBoxLadders.get());
        try{freezeDiagnostics=physics.enableFreezeDiagnostics(sources);}
        catch(RuntimeException diagnosticFailure){CreateManaIndustry.LOGGER.warn(CMILog.PACKAGES + "freeze diagnostics unavailable; physics continues",diagnosticFailure);}
        worldPrefetch=new PackageWorldPrefetchGpu(resourceEpochs.incrementAndGet(),sources);
        lightObservers=new PackageLightObserverClient(level,physics,pool,styles,resourceEpochs.incrementAndGet(),ox,oy,oz,reason->failure=reason);
        physics.sampleObservers(0);
        physics.publish();physics.source(pool,(float)ox,(float)oy,(float)oz);
        clock.reset();chainClock.reset();heartbeatTick=Long.MIN_VALUE;failure=null;current=this;
        // Shared GPU/model resources exist before readiness is advertised. TRACK then builds
        // epoch-specific query/checkpoint resources before a following OFFER can freeze Create.
        PackageAuthorityClient.capabilities(PackageAuthorityClient.readyFlags(true,chainProtocol));
    }
    private void pollFreezeDiagnostics(){
        if(freezeDiagnostics==null)return;
        try{freezeDiagnostics.poll(event->{
            CreateManaIndustry.LOGGER.debug(CMILog.PACKAGES + "free package frozen reason={} stage={} stillFrozen={} dimension={} id={} generation={} lease={} body={} index={} revision={} step={} center={},{},{} halfHeight={} velocity={},{},{} {}",
                    event.reason(),event.stage(),event.stillFrozen(),level.dimension().location(),event.id(),event.generation(),event.lease(),event.body(),event.index(),event.revision(),event.step(),
                    event.x()+ox,event.y()+oy,event.z()+oz,event.halfHeight(),event.vx(),event.vy(),event.vz(),event.context()+PackageCollisionRuntime.forLevel(level).freezeCaptureContext(event));
        },summary->{
            long now=System.nanoTime();
            if((summary.frozen()>0&&now>=nextFreezeSummary)||(summary.frozen()==0&&lastFrozen>0)){
                CreateManaIndustry.LOGGER.debug(CMILog.PACKAGES + "free package freeze summary frozen={} changed={} deferred={} reasons={}",
                        summary.frozen(),summary.changed(),summary.deferred(),summary.description());
                nextFreezeSummary=now+10_000_000_000L;
            }
            lastFrozen=summary.frozen();
        });}catch(RuntimeException failure){disableFreezeDiagnostics(failure);}
    }
    private void captureFreezeDiagnostics(){
        if(freezeDiagnostics==null)return;
        try{freezeDiagnostics.capture(physics.freeStateBuffer(),physics.freeCount(),physics.environment(),System.nanoTime());}
        catch(RuntimeException failure){disableFreezeDiagnostics(failure);}
    }
    private void disableFreezeDiagnostics(RuntimeException failure){
        CreateManaIndustry.LOGGER.warn(CMILog.PACKAGES + "freeze diagnostics stopped; physics continues",failure);
        physics.disableFreezeDiagnostics();freezeDiagnostics=null;
    }
    private boolean drain(Function<String,String> sources) {
        // ACKs have their own bounded budget; hundreds of active journals must
        // not wait behind a 64-record admission quota and fill while waiting.
        var environment=physics.environment();var acknowledgement=packets.pollAcknowledgement();
        if(acknowledgement!=null){
            if(environment!=null)environment.beginAcknowledgements();
            try {
                for(int n=0;acknowledgement!=null;n++){
                    var acquisition=regions.get(acknowledgement.region());
                    if(acquisition!=null&&acknowledgement.epoch()==acquisition.epoch()&&acknowledgement.regionRevision()==acquisition.revision())acquisition.receive(acknowledgement);
                    if(n+1==PackageEnvironmentGpu.MAX_EVENTS)break;
                    acknowledgement=packets.pollAcknowledgement();
                }
            }finally{if(environment!=null)environment.endAcknowledgements();}
        }
        for(int n=0;n<PACKETS_PER_FRAME;n++) {
            var packet=packets.pollControl();if(packet==null)break;var acquisition=regions.get(packet.region());
            if(lightObservers!=null&&(packet.action()==ClientboundPackagePacket.OFFER||packet.action()==ClientboundPackagePacket.RELEASED))
                lightObservers.authority(packet);
            if(acquisition!=null && (packet.epoch()!=acquisition.epoch() || packet.regionRevision()!=acquisition.revision())) {
                if(packet.action()!=ClientboundPackagePacket.OFFER)continue;
                // A replacement drains only this region. Unrelated bodies keep their states,
                // outstanding ACKs and simulation clock. Late offers cannot revoke a newer epoch.
                if(packet.epoch()<acquisition.epoch()||packet.epoch()==acquisition.epoch()&&packet.regionRevision()<acquisition.revision())continue;
                PackageAuthorityClient.retireRegion(acquisition);
                if(!acquisition.replacementReady()){packets.addLast(packet);break;}
                PackageAuthorityClient.closeRegion(acquisition);regions.remove(packet.region());acquisition=null;
            }
            if(acquisition==null && packet.action()==ClientboundPackagePacket.OFFER) {
                if(regions.size()>=MAX_REGIONS) {refuse(packet);continue;}

                if(freeInteraction==null){freeInteraction=new PackageFreeInteractionClient(physics,pool,resourceEpochs.incrementAndGet(),ox,oy,oz,sources);freeInteraction.chainInteraction(chainInteraction);}
                var detector=new PackageDeltaGpu(Math.min(131072,pool.capacity()),sources,true);
                try {
                    acquisition=PackageAuthorityClient.openFreeAcquisition(packet.region(),packet.epoch(),packet.regionRevision(),
                            ox,oy,oz,physics,pool,detector,styles,this::light,reason->failure=reason);

                }catch(RuntimeException error){detector.close();throw error;}
                var owner=acquisition;
                owner.bodyOwnership(body->environmentOwners.put(body,owner),body->environmentOwners.remove(body,owner));
                regions.put(packet.region(),acquisition);
            }
            if(acquisition!=null)acquisition.receive(packet);else if(packet.baseline()!=null)refuse(packet);
        }
        return true;
    }
    private int light(ClientboundPackagePacket offer) {
        var pose=offer.baseline().snapshot().pose();
        var pos=BlockPos.containing(pose.x(),pose.y()+offer.height()*.85f,pose.z());
        return net.minecraft.client.renderer.LightTexture.pack(level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,pos),
                level.getBrightness(net.minecraft.world.level.LightLayer.SKY,pos));
    }
    private boolean drainChains(Function<String,String> sources) {
        for(int n=0;n<PACKETS_PER_FRAME && !chainPackets.isEmpty();n++) {
            var packet=chainPackets.removeFirst();
            if(chainAcquisition!=null && packet.epoch()!=chainAcquisition.epoch()) {
                if(packet.epoch()<chainAcquisition.epoch())continue;
                if(packet.action()!=ClientboundChainPackagePacket.TRACK)continue;
                PackageAuthorityClient.closeAll("Chain authority namespace changed",true);return false;
            }
            if(packet.action()==ClientboundChainPackagePacket.CLOSE) {
                if(chainAcquisition!=null){PackageAuthorityClient.closeAll("Chain authority closed by server",true);return false;}
                continue;
            }
            if(chainAcquisition==null && (packet.action()==ClientboundChainPackagePacket.TRACK||packet.action()==ClientboundChainPackagePacket.OFFER)) {
                var bootstrap=PackageAuthorityClient.chainTable(packet.dimension(),packet.epoch());
                if(bootstrap.isEmpty()||bootstrap.getFirst().index()!=0)continue;
                openChains(packet.epoch(),sources);
                for(var track:bootstrap)PackageChainClientOwnership.INSTANCE.track(track);
                chainAcquisition.restoreTracks(bootstrap);
            }
            if(chainAcquisition==null){if(packet.action()==ClientboundChainPackagePacket.OFFER)refuseChain(packet);continue;}
            if(packet.action()==ClientboundChainPackagePacket.TRACK)PackageChainClientOwnership.INSTANCE.track(packet.track());
            if(packet.action()==ClientboundChainPackagePacket.RELEASED)PackageChainClientOwnership.INSTANCE.terminalNotice(packet);
            chainAcquisition.receive(packet);
        }
        return true;
    }
    private void openChains(long epoch,Function<String,String> sources) {
        int capacity=Math.min(131072,pool.capacity());
        chainFrames=new PackageChainFrameScene(level,131072,ox,oy,oz,sources,com.iridium126.createmanaindustry.CreateManaIndustry.SABLE_ACTIVE);
        chainFrames.beginFrame(renderFrame);
        chainTracks=new PackageChainTrackGpu(capacity,131072,1_048_576,sources);
        chainChannel=new PackageChainEventChannel(chainTracks,epoch,1,PackageAuthorityClient.encoder(),new PackageChainEventChannel.Transport() {
            @Override public Object prepare(long e,long r,long sequence,java.nio.ByteBuffer bytes) {
                var body=new byte[bytes.remaining()];bytes.get(body);
                return new ServerboundChainPackagePacket(ServerboundChainPackagePacket.EVENTS,e,0,null,0,0,0,sequence,body);
            }
            @Override public boolean send(long e,long r,long sequence,java.nio.ByteBuffer bytes){throw new IllegalStateException("Chain transport requires worker preparation");}
            @Override public boolean sendPrepared(long e,long r,long sequence,Object prepared,java.nio.ByteBuffer bytes) {
                if(Minecraft.getInstance().getConnection()==null)return false;
                PacketDistributor.sendToServer((ServerboundChainPackagePacket)prepared);return true;
            }
            @Override public void failed(String reason){failure=reason;}
        });
        var nativeOwnership=PackageChainClientOwnership.INSTANCE;
        chainAcquisition=new PackageChainAcquisitionGpu(level.dimension().location(),epoch,ox,oy,oz,physics,pool,chainTracks,chainChannel,
                styles,this::chainLight,
                nativeOwnership::hook,nativeOwnership::pendulum,new PackageChainAcquisitionGpu.Transport() {
            @Override public void control(int action,ClientboundChainPackagePacket checkpoint,int candidate) {
                if(Minecraft.getInstance().getConnection()!=null)PacketDistributor.sendToServer(ServerboundChainPackagePacket.control(action,epoch,checkpoint.baseline(),candidate));
            }
            @Override public void activated(ClientboundChainPackagePacket offer,ClientboundChainPackagePacket active,ClientboundChainPackagePacket.Track track,int candidate,int slot) {
                nativeOwnership.activated(offer,active,track,candidate);
            }
            @Override public void released(ClientboundChainPackagePacket offer,com.iridium126.createmanaindustry.content.logistics.gpupackage.PackageChainAuthority.Baseline baseline) {
                nativeOwnership.released(offer,baseline);
            }
            @Override public void released(ClientboundChainPackagePacket offer,com.iridium126.createmanaindustry.content.logistics.gpupackage.PackageChainAuthority.Baseline baseline,PackagePoseQueryGpu.Result pose) {
                nativeOwnership.released(offer,baseline,pose,ox,oy,oz);
            }
        });
        chainAcquisition.nativeOrigins(chainFrames::origin);
        chainQueries=new PackagePoseQueryGpu(capacity,epoch,sources);chainAcquisition.poseQueries(chainQueries);
        chainCheckpoints=new PackageChainCheckpointGpu(capacity,epoch,sources);checkpointVersion=-1;checkpointCount=-1;
        chainInteraction=new PackageChainInteractionClient(chainAcquisition,ox,oy,oz);
        if(freeInteraction!=null)freeInteraction.chainInteraction(chainInteraction);
        nativeOwnership.attach(chainAcquisition,chainCheckpoints,chainFrames,ox,oy,oz,reason->failure=reason);
    }
    private boolean chainCovered(ClientboundChainPackagePacket offer,ClientboundChainPackagePacket checkpoint) {
        if(!PackageChainClientOwnership.INSTANCE.covered(offer,checkpoint))return false;
        var probe=chainLightProbe(offer);if(probe==null)return false;
        var collisions=PackageCollisionRuntime.forLevel(level);
        return collisions.requestLight(probe.bounds())&&collisions.gpuLightCovered(probe.bounds());
    }
    private ChainLightProbe chainLightProbe(ClientboundChainPackagePacket packet) {
        var pendulum=PackageChainClientOwnership.INSTANCE.pendulum(packet,packet);
        var pose=packet.baseline().state().pose();
        var local=pendulum==null?new net.minecraft.world.phys.Vec3(pose.x(),pose.y()-9./16,pose.z()):new net.minecraft.world.phys.Vec3(pendulum.x(),pendulum.y(),pendulum.z());
        var world=chainFrames==null?null:chainFrames.worldPosition(packet.baseline().track(),local);
        if(world==null)return null;
        var pos=BlockPos.containing(world.x,world.y,world.z);
        return new ChainLightProbe(pos,new net.minecraft.world.phys.AABB(pos).inflate(3));
    }
    private int chainLight(ClientboundChainPackagePacket packet) {
        var probe=chainLightProbe(packet);
        if(probe==null)throw new IllegalArgumentException("Chain light frame unavailable");
        var collisions=PackageCollisionRuntime.forLevel(level);
        if(!collisions.requestLight(probe.bounds())||!collisions.gpuLightCovered(probe.bounds()))
            throw new IllegalArgumentException("Chain world light coverage unavailable");
        var pos=probe.block();
        return net.minecraft.client.renderer.LightTexture.pack(level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK,pos),
                level.getBrightness(net.minecraft.world.level.LightLayer.SKY,pos));
    }
    private static void refuseChain(ClientboundChainPackagePacket packet) {
        PacketDistributor.sendToServer(ServerboundChainPackagePacket.control(ServerboundChainPackagePacket.RELEASE,packet.epoch(),packet.baseline(),0));
    }
    private static void refuse(ClientboundPackagePacket packet) {
        PacketDistributor.sendToServer(ServerboundPackagePacket.control(ServerboundPackagePacket.RELEASE,
                packet.region(),packet.epoch(),packet.baseline()));
    }
    /** AuthorityClient closes admission and delta rings FIRST, then calls this from every exit path. */
    public static void revoked(String reason){if(current!=null)current.dispose(reason);}
    private void dispose(String reason) {
        try {
            if(current==this)current=null;
            prepareTiming.close();
            if(forceCapture!=null)forceCapture.close();forceCapture=null;
            if(forceGpu!=null)forceGpu.close();forceGpu=null;
            if(lightObservers!=null)lightObservers.close();lightObservers=null;
            if(chainInteraction!=null)chainInteraction.close();chainInteraction=null;
            if(freeInteraction!=null)freeInteraction.close();freeInteraction=null;
            PackageChainClientOwnership.INSTANCE.close();
            if(chainCheckpoints!=null)chainCheckpoints.close();chainCheckpoints=null;checkpointVersion=-1;checkpointCount=-1;
            if(chainAcquisition!=null)chainAcquisition.close();chainAcquisition=null;
            if(chainQueries!=null)chainQueries.close();chainQueries=null;
            if(chainChannel!=null)chainChannel.close();else if(chainTracks!=null)chainTracks.close();chainChannel=null;chainTracks=null;
            if(pool!=null)pool.chainFrames(0,0);
            if(chainFrames!=null)chainFrames.close();chainFrames=null;
            packets.clear();chainPackets.clear();environmentUplink.clear();environmentOwners.clear();regions.clear();clock.reset();chainClock.reset();styles=Map.of();level=null;shaderBoundary=null;interpolation=1;freeDisplayClock=chainDisplayClock=false;
            if(pool!=null){pool.chainInterpolation(Float.NaN);pool.reset();}pool=null;
            if(worldPrefetch!=null)worldPrefetch.close();worldPrefetch=null;
            if(physics!=null)physics.close();physics=null;
            freezeDiagnostics=null;nextFreezeSummary=0;lastFrozen=0;
            failure=null;status=reason;retryAfter=System.nanoTime()+5_000_000_000L;
            statusRegions=statusBodies=statusActive=-1;
        } finally {
            // Revocation can run inside a captured pre-shadow compute boundary.
            // Discard deleted names now, before another subsystem can reuse them.
            com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState.resourcesRetired();
        }
    }
}
