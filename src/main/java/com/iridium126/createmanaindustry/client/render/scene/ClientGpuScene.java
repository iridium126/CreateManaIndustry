package com.iridium126.createmanaindustry.client.render.scene;
import com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState;
import com.iridium126.createmanaindustry.client.particles.engine.*;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ShadowReceiverContract;
import com.iridium126.createmanaindustry.client.particles.shaderpack.StormMaterialInputs;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackSession;

import java.util.Set;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.greattrick.sharedfate.SharedFateGpu;
import com.iridium126.createmanaindustry.client.greattrick.partition.PartitionGpu;
import com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime;
import com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers;
import com.iridium126.createmanaindustry.client.render.amethystthruster.AmethystThrusterPlumes;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import static com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.*;
import org.joml.Matrix4fc;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/** Fixed business composition and render-scope lifecycle. No plugin registration. */
public final class ClientGpuScene {

    public final com.iridium126.createmanaindustry.client.gpu.profile.GpuBudgetLedger budgets=new com.iridium126.createmanaindustry.client.gpu.profile.GpuBudgetLedger();
    public final ParticleFrameProfiler profiler = new ParticleFrameProfiler();
    /** Accumulated GPU ms measured inside the shader-pack hook (timer ring). */
    private double externalHookGpuMs = 0;

    // ---- Split-frame handoff (AFTER_SKY compute -> AFTER_LEVEL draws) ------
    /** Set by beginFrame when its guards passed; drives endFrame accounting. */
    private boolean frameAttempted = false;
    /** Set only when the compute phase committed fully; gates ALL draw submission. */
    private boolean frameArmed = false;
    /** beginFrame submission clock; endFrame falls back to it before timer samples flow. */
    private long frameStartNanos = 0;
    private long computeSubmitNanos;
    private boolean frameTiming,frameDetails,frameThrottle,cpuFallback;
    private final ParticleSimulationClock simulationClock=new ParticleSimulationClock();
    private com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication lastSimulation;
    private long simulationEpoch;
    private final ModelRenderPublication modelDisplay=new ModelRenderPublication();
    private com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication previousSimulation;
    private float displayTimeSec, displayAlpha;
    private boolean mainPrepared;
    private long displayPublicationId=-1;
    public float displayTimeSec(){return displayTimeSec;}
    public int bodyOrder(int permutation){return modelDisplay.bodyOrder(permutation);}
    public int stormGhostCount(){return modelDisplay.stormGhostCount();}
    public long displayPublicationId(){return displayPublicationId;}

    // Fixed owners keep independent clocks; this root sequences their render transaction.
    private long lastErrorTime = 0;
    private final com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing computeTimer = new com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing(4,budgets::gpu,(frame,generation,ms)->{com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver.sample("scene.compute",frame,generation,Double.NaN,ms);});
    private final com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing drawTimer = new com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing(4,budgets::gpu,(frame,generation,ms)->com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver.sample("scene.draw",frame,generation,Double.NaN,ms));

    /** Accumulates one completed hook-side timer query (GPU ms, lagged). */
    public synchronized void addExternalGpuMs(double ms) {
        if(frameThrottle)this.externalHookGpuMs += Math.max(0.0, ms);
        budgets.gpu(Math.max(0,ms));
    }

    /** Latch all collection modes once, before primary world rendering. */
    private void measurementBoundary() {
        if(ModelShadowFrame.begin())
            ClientFrameCapture.INSTANCE.invalidate("shadow casting changed at frame boundary");
        com.iridium126.createmanaindustry.client.particles.engine.ClientFrameCapture.INSTANCE.sceneFrame(renderFrameToken());
        ParticleDiagnostics.INSTANCE.applyRequestedState();
        boolean details=ClientConfig.particleEnabled&&ParticleDiagnostics.INSTANCE.enabled();
        boolean throttle=ClientConfig.particleEnabled&&ClientConfig.particleAutoThrottle;
        boolean timing=details||throttle||com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver.active();
        if(frameTiming!=timing||frameDetails!=details||frameThrottle!=throttle) {
            computeTimer.close();drawTimer.close();externalHookGpuMs=0;
        }
        if(frameThrottle!=throttle) {
            profiler.reset();
            if(CreateManaIndustry.IRIS_ACTIVE)
                com.iridium126.createmanaindustry.client.particles.shaderpack.CMIPackEntityMergeHook.discardPendingMeasurements();
            if(CreateManaIndustry.IRIS_ACTIVE)
                com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.discardPendingMeasurements();
        }
        frameTiming=timing;frameDetails=details;frameThrottle=throttle;
        if(CreateManaIndustry.IRIS_ACTIVE)
            com.iridium126.createmanaindustry.client.particles.shaderpack.CMIPackEntityMergeHook.measurementMode(timing,details);
        if(CreateManaIndustry.IRIS_ACTIVE)
            com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.measurementMode(timing,details);
    }

    // ------------------------------------------------------------------
    // Frame hooks: optional pre-shadow preparation, AFTER_SKY reuse/fallback,
    // AFTER_LEVEL drawing and timing. The main camera scope supplies immutable
    // matrices and one frame token; nested/auxiliary calls cannot advance it.
    // ------------------------------------------------------------------

    private final ParticleFrameLatch levelFrame = new ParticleFrameLatch();
    private final AmethystThrusterPlumes thrusterPlumes = new AmethystThrusterPlumes();
    private final com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator frameCoordinator =
            new com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator();
    private final GpuComputeState computeState = new GpuComputeState(false,true);
    private final org.joml.Matrix4f levelView = new org.joml.Matrix4f();
    private final org.joml.Matrix4f levelProjection = new org.joml.Matrix4f();
    private final Matrix4f levelInverseView = new Matrix4f();
    private final Matrix4f levelInverseProjection = new Matrix4f();
    private final Matrix4f levelViewProjection = new Matrix4f();
    private boolean cameraDerived;
    private Camera levelCamera;
    private DeltaTracker levelDelta;
    private net.minecraft.client.multiplayer.ClientLevel frameLevel;

    public void enterLevelFrame(boolean mainRenderer) {
        var mc = Minecraft.getInstance();
        if (levelFrame.enter(mainRenderer && mc.level != null)) {
            WorldFrameInputs.INSTANCE.begin(renderFrameToken());
            if (CreateManaIndustry.SABLE_ACTIVE)
                com.iridium126.createmanaindustry.client.xessfg.SableMotion.begin(mc.level);
            measurementBoundary();
            levelCamera = null;
            levelDelta = null;
            frameLevel = mc.level;
            frameAttempted = frameArmed = mainPrepared = false;
            frameCoordinator.abort();
        }
    }

    public void captureLevelFrame(Camera camera, Matrix4fc view, Matrix4fc projection, DeltaTracker delta) {
        if (!levelFrame.primary() || camera != Minecraft.getInstance().gameRenderer.getMainCamera()) return;
        levelCamera = camera;
        levelDelta = delta;
        levelView.set(view);
        levelProjection.set(projection);
        cameraDerived = false;
        ClientFrameCapture.INSTANCE.camera(renderFrameToken(),camera,projection);
    }

    public void leaveLevelFrame() {
        boolean primary = levelFrame.primary();
        try {
            if (primary && frameAttempted) {
                ParticleDiagnostics.INSTANCE.resumeCpu();
                ParticleDiagnostics.INSTANCE.end();
            }
        } finally {
            if (primary) {
                frameAttempted = frameArmed = mainPrepared = false;
                frameCoordinator.abort();
                levelCamera = null;
                levelDelta = null;
                frameLevel = null;
            }
            if (primary) {
                WorldFrameInputs.INSTANCE.end();
                modelDisplay.endFrame();
            }
            levelFrame.leave();
        }
    }

    public long renderFrameToken(){return levelFrame.token();}
    public boolean primaryLevelFrame(){return levelFrame.primary();}
    public boolean acceptsBurnerModels() {
        return levelFrame.primary() && frameAttempted && frameLevel == Minecraft.getInstance().level
                && ClientConfig.particleEnabled && particles.available() && !ParticlePrograms.INSTANCE.needsRebuild();
    }
    public boolean applyWorldEffectCamera(com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectProgram shader){
        if(!levelFrame.primary()||levelCamera==null||frameLevel!=Minecraft.getInstance().level)return false;
        deriveCamera();
        var projection=shader.getUniform("CmiWorldCamera.IProjMat");if(projection!=null)projection.setMatrix(levelInverseProjection);
        var view=shader.getUniform("CmiWorldCamera.IViewMat");if(view!=null)view.setMatrix(levelInverseView);
        var camera=shader.getUniform("CmiWorldCamera.CameraPosition");var p=levelCamera.getPosition();if(camera!=null)camera.setVector((float)p.x,(float)p.y,(float)p.z);
        return true;
    }
    public boolean worldEffectViewProjection(org.joml.Matrix4f destination) {
        if(!levelFrame.primary()||levelCamera==null||frameLevel!=Minecraft.getInstance().level)return false;
        deriveCamera();
        destination.set(levelViewProjection);
        return true;
    }

    private void deriveCamera() {
        if (cameraDerived) return;
        levelInverseProjection.set(levelProjection).invert();
        levelInverseView.set(levelView).invert();
        levelViewProjection.set(levelProjection).mul(levelView);
        cameraDerived = true;
    }

    private boolean preparedFrameReady(){return levelFrame.ready()&&frameCoordinator.publication()!=null&&frameLevel==Minecraft.getInstance().level;}
    public boolean currentFrameReady(){return preparedFrameReady();}
    public void breakStormDisplayHistory(){modelDisplay.breakHistory();}
    public void prepareParticleShadowPoses(int commands,int instances){modelDisplay.prepareShadowPoses(commands,instances);}
    /** Called after Iris pipeline setup but before any shadow camera/state is installed. */
    public boolean prepareCurrentFrame(){
        if(!levelFrame.primary()||levelCamera==null||frameLevel!=Minecraft.getInstance().level)return false;
        if(!ClientConfig.shaderPackIntegration||!dev.engine_room.flywheel.lib.util.ShadersModHelper.isShaderPackInUse())return false;
        if(!levelFrame.claim())return preparedFrameReady();
        try {
            computeFrame(levelCamera,levelView,levelProjection,levelDelta);
        } catch (RuntimeException | LinkageError failure) {
            frameArmed = false;
            frameCoordinator.abort();
            CreateManaIndustry.LOGGER.warn(CMILog.PARTICLES + "pre-shadow preparation failed", failure);
        }
        levelFrame.complete(frameArmed);
        // This is a submission entry, not a particle consumer. In particular,
        // do not immediately join a prefix just submitted for terrain overlap.
        return preparedFrameReady();
    }
    public void beginFrame(Camera camera, Matrix4fc view, Matrix4fc projectionMatrix, DeltaTracker deltaTracker) {
        if(camera!=Minecraft.getInstance().gameRenderer.getMainCamera())return;
        if(levelFrame.active()){
            if(!levelFrame.claim()){return;}
            computeFrame(levelCamera,levelView,levelProjection,levelDelta);levelFrame.complete(frameArmed);return;
        }
        measurementBoundary();
        ClientFrameCapture.INSTANCE.camera(renderFrameToken(),camera,projectionMatrix);
        computeFrame(camera,view,projectionMatrix,deltaTracker);
    }
    private void computeFrame(Camera camera, Matrix4fc view, Matrix4fc projectionMatrix, DeltaTracker deltaTracker) {
        computeState.capture();
        try{computeFrameInternal(camera,view,projectionMatrix,deltaTracker);}finally{computeState.restore();}
    }
    private void computeFrameInternal(Camera camera, Matrix4fc view, Matrix4fc projectionMatrix, DeltaTracker deltaTracker) {
        this.frameAttempted = false;
        this.frameArmed = false;
        this.displayPublicationId = -1;
        this.mainPrepared = false;
        this.frameCoordinator.abort();
        budgets.begin(renderFrameToken(),frameDetails);
        com.iridium126.createmanaindustry.client.particles.engine.spatial.SpatialQueryRuntime.INSTANCE.poll();
        particles.pollCommittedAttackBatches();
        if(!ClientConfig.particleEnabled) { particles.clearParticles();return; }
        if(Minecraft.getInstance().level==null)return;
        ParticleBuffers.INSTANCE.clearDisplayResources();
        try(var accounting=budgets.prepare()){if(!particles.prepareResources())return;}
        profiler.setBudget((float)ClientConfig.particleBudgetMs);
        this.frameAttempted = true;
        this.cpuFallback=frameThrottle&&!computeTimer.sampled();
        if(cpuFallback)this.frameStartNanos = System.nanoTime();
        ParticleDiagnostics.INSTANCE.begin();
        boolean timedCompute=frameTiming&&this.computeTimer.begin(true,renderFrameToken(),ParticleRuntime.INSTANCE.currentGeneration()+1), computeSucceeded=false;
        try(var accounting=budgets.prepare()) {
            float partialTick=deltaTracker.getGameTimeDeltaPartialTick(false);
            simulationClock.beginFrame(Minecraft.getInstance().level,Minecraft.getInstance().level.getGameTime(),partialTick,Minecraft.getInstance().isPaused());
            if(simulationEpoch!=simulationClock.epoch()){simulationEpoch=simulationClock.epoch();lastSimulation=previousSimulation=null;}
            ParticleRenderer.INSTANCE.beginFrame();
            while(simulationClock.hasStep()){
                long tick=simulationClock.nextTick();
                frameCoordinator.begin(renderFrameToken());
                var work=particles.prepareInput(camera,view,projectionMatrix,deltaTracker,frameCoordinator,profiler.emissionScale(),tick);
                try{
                    if(work.hasWork()){
                        frameCoordinator.simulate();work.simulate();
                        finishComputedFrame(work);
                    }else frameCoordinator.abort();
                }finally{if(work.committed()||!work.hasWork())simulationClock.commit(tick);work.close();}
            }
            particles.receiveNativeDisplayHistory();
            if(lastSimulation!=null&&lastSimulation.generation()==particles.currentGeneration()){
                frameCoordinator.begin(renderFrameToken());
                float alpha=simulationClock.alpha();displayTimeSec=AllayStormRuntime.INSTANCE.timeSec()-.05f+alpha*.05f;
                var nativeView=particles.nativeDisplayView(partialTick,Minecraft.getInstance().isPaused());
                var display=modelDisplay.prepare(ParticleBuffers.INSTANCE,ParticlePrograms.INSTANCE,lastSimulation,previousSimulation,
                        alpha,displayTimeSec,camera,view,projectionMatrix,nativeView,partialTick);
                displayTimeSec=display.timeSec();
                displayPublicationId=display.id();
                com.iridium126.createmanaindustry.client.packages.render.PackageRuntime.INSTANCE.freezeDisplay(display.id());
                frameCoordinator.display(lastSimulation,display.pool(),display.commands(),display.counter(),display.permutation());frameArmed=true;
                ClientFrameCapture.INSTANCE.displayPublication(renderFrameToken(),display.id(),lastSimulation.generation());
                displayAlpha=display.alpha();
            }
            computeSucceeded=true;
        } catch (RuntimeException | LinkageError e) {
            this.frameArmed = false;
            this.frameCoordinator.abort();
            particles.recoverFailedInputs();
            com.iridium126.createmanaindustry.client.packages.authority.PackageAuthorityClient.closeAll("Particle frame failed",true);
            long now = System.currentTimeMillis();
            if (now - this.lastErrorTime > 5000) {
                this.lastErrorTime = now;
                CreateManaIndustry.LOGGER.error(CMILog.PARTICLES + "compute phase failed", e);
            }
        } finally {
            if(timedCompute)this.computeTimer.end(computeSucceeded);
            if(cpuFallback)this.computeSubmitNanos = System.nanoTime() - this.frameStartNanos;
            ParticleDiagnostics.INSTANCE.mark("world");
            ParticleDiagnostics.INSTANCE.pauseCpu();
        }
    }
    public void prepareMainDraw(org.joml.Matrix4fc view, org.joml.Matrix4fc projection, boolean iris) {
        if (!preparedFrameReady() || mainPrepared || levelCamera == null) return;
        mainPrepared = true;
        var inputs = WorldFrameInputs.INSTANCE;
        if (!iris && inputs.opaque() == null) {
            var target = Minecraft.getInstance().getMainRenderTarget();
            inputs.opaque(target.getDepthTextureId(), target.width, target.height);
        }
        var depth = inputs.opaque();
        inputs.boundOpaqueWork(view, projection, levelCamera.getPosition(), simulationClock.completedTick()-1, displayAlpha);
        computeState.capture();
        try {
            modelDisplay.prepareMain(depth, projection);
            StormLodGpu.INSTANCE.prepare(particles.currentGeneration(),levelCamera,view,projection,
                    simulationClock.completedTick()-1,displayAlpha);
            StormLodGpu.INSTANCE.commit(particles.currentGeneration());
            boolean trackStorm=ClientConfig.shaderPackIntegration &&
                    com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.active() &&
                    dev.engine_room.flywheel.lib.util.ShadersModHelper.isShaderPackInUse();
            modelDisplay.captureCounts(trackStorm);
            if (iris && trackStorm && modelDisplay.stormGhostCount()>=StormMaterialInputs.TILE_MIN_MEMBERS) {
                var inventory=ShaderPackSession.current().inventory();
                var pack=ShadowReceiverContract.resolve(inventory).pack();
                if (StormMaterialInputs.tileBodies(pack))
                    modelDisplay.prepareBodyTiles(ParticleBuffers.INSTANCE,levelCamera);
            }
        } finally {
            computeState.restore();
        }
    }

    private void finishComputedFrame(ParticleRuntime.FrameCandidate work){
        frameCoordinator.generate();work.generate();frameCoordinator.cullSort();work.cullSort();
        var publication=work.preparePublication();
        ScenePublicationPolicy.validate(publication,publication.generation(),StarfallGpuBuffers.INSTANCE.candidateGeneration(),work.packageVersion());
        renderInput=work.commit();frameCoordinator.publish(publication);previousSimulation=lastSimulation;lastSimulation=publication;work.consumeInputs();
        ParticleChainCapture.INSTANCE.publication(publication);
        com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualFrame.publish(AllayStormRuntime.INSTANCE.visualFrame(renderFrameToken(),publication.generation()));frameArmed=true;
    }
    /**
     * Phase D of the split frame: submits every draw pass (honouring the
     * merge-hook arbitration latch) and folds the lagged timer samples of BOTH
     * phases into the throttle. Always records costing whenever the compute
     * phase attempted, so throttle continuity survives aborted frames.
     */
    public void endFrame(Camera camera, Matrix4fc view, Matrix4fc projectionMatrix) {
        if(camera!=Minecraft.getInstance().gameRenderer.getMainCamera()||levelFrame.active()&&!levelFrame.primary())return;
        if (!particles.available() || !ClientConfig.particleEnabled || !this.frameAttempted)
            return;
        prepareMainDraw(view, projectionMatrix, com.iridium126.createmanaindustry.CreateManaIndustry.IRIS_ACTIVE
                && dev.engine_room.flywheel.lib.util.ShadersModHelper.isShaderPackInUse());
        long drawStartNanos = cpuFallback?System.nanoTime():0;
        ParticleDiagnostics.INSTANCE.resumeCpu();
        ParticleDiagnostics.INSTANCE.mark("draw");
        try {
            // An aborted compute phase leaves frameArmed clear; the last fully
            // committed generation simply persists one more frame undrawn.
            if (this.frameArmed) {
                this.frameCoordinator.draw();
                try(var accounting=budgets.prepare()) { ParticleRenderer.INSTANCE.draw(renderInput,frameCoordinator.publication(),camera,view,projectionMatrix,frameTiming?drawTimer:null); }
                finally { this.frameCoordinator.finishDraw(); }
            } else if (BurnerAllayGpu.INSTANCE.pending(renderFrameToken())) {
                try (var accounting = budgets.prepare()) {
                    ParticleRenderer.INSTANCE.draw(null, null, camera, view, projectionMatrix, null);
                }
            }
        } finally {
            BurnerAllayGpu.INSTANCE.finishFrame(renderFrameToken(), view);
            // Prefer the lagged GPU-side cost of BOTH phases (each ring reads a
            // 3-frame-old completed sample, summed); fall back to CPU submit
            // time across beginFrame..endFrame until samples flow. Hook-side
            // GPU work (shader-pack MODEL draw) is measured by its own timer
            // ring and folded in so the throttle sees the full per-frame cost.
            if(frameThrottle) {
                double baseMs;
                if (this.computeTimer.sampled())
                    baseMs = this.computeTimer.lastMs() + (particles.idle()?0:this.drawTimer.lastMs());
                else
                    baseMs = (this.computeSubmitNanos + System.nanoTime() - drawStartNanos) / 1_000_000.0;
                synchronized (this) {
                    baseMs += this.externalHookGpuMs;
                    this.externalHookGpuMs = 0;
                }
                this.profiler.record(baseMs, true);
            }

            ParticleDiagnostics.INSTANCE.end();
            this.frameAttempted = false;
            this.frameArmed = false;
        }
    }
    public static final ClientGpuScene INSTANCE=new ClientGpuScene();
    private ParticleRenderFrame renderInput;
    private final ParticleRuntime particles=ParticleRuntime.INSTANCE;
    private ClientGpuScene() {}
    /** Immutable publication, valid only for this render scope. */
    public com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication publication() {
        return currentFrameReady()?frameCoordinator.publication():null;
    }
    public void drawThrusterPlumes(RenderLevelStageEvent event) {
        var mc = Minecraft.getInstance();
        if (event.getCamera() != mc.gameRenderer.getMainCamera()
                || levelFrame.active() && (!levelFrame.primary() || frameLevel != mc.level)) return;
        thrusterPlumes.render(event);
    }
    public void requestProgramRebuild() {
        thrusterPlumes.close();
        simulationClock.reset();lastSimulation=previousSimulation=null;modelDisplay.close();SceneDepthPyramid.INSTANCE.close();ParticleBuffers.INSTANCE.clearDisplayResources();
        com.iridium126.createmanaindustry.client.render.mist.MistClientHandler.refreshPalette();
        com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects.reload();
        frameCoordinator.abort();frameArmed=false;
        com.iridium126.createmanaindustry.client.greattrick.sharedfate.SharedFateGpu.INSTANCE.close();
        com.iridium126.createmanaindustry.client.greattrick.partition.PartitionGpu.INSTANCE.close();
        if(CreateManaIndustry.HEX_ACTIVE)com.iridium126.createmanaindustry.client.hex.pattern.HexPatternService.requestReload();
        if(CreateManaIndustry.IRIS_ACTIVE)com.iridium126.createmanaindustry.client.particles.shaderpack.CMIPackEntityMergeHook.invalidatePrograms();
        if(CreateManaIndustry.IRIS_ACTIVE)com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.reload();
        com.iridium126.createmanaindustry.client.packages.render.PackageRuntime.INSTANCE.reload();
        particles.reloadPrograms();
    }
    public void onLevelChanged() {
        thrusterPlumes.resetWorld();
        simulationClock.reset();lastSimulation=previousSimulation=null;modelDisplay.close();SceneDepthPyramid.INSTANCE.close();ParticleBuffers.INSTANCE.clearDisplayResources();
        if(CreateManaIndustry.IRIS_ACTIVE)com.iridium126.createmanaindustry.client.particles.shaderpack.CMIPackEntityMergeHook.invalidatePrograms();
        com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects.clear();
        com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualFrame.clear();
        com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualProbe.clear();
        frameCoordinator.abort();frameArmed=frameAttempted=false;
        resetMeasurements();
        if(CreateManaIndustry.HEX_ACTIVE)com.iridium126.createmanaindustry.client.hex.pattern.HexPatternService.requestReload();
        com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.resetStormState();
        com.iridium126.createmanaindustry.client.allaystorm.StormFeedback.INSTANCE.reset();
        com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime.INSTANCE.reset();
        com.iridium126.createmanaindustry.client.packages.render.PackageRuntime.INSTANCE.reset();
        particles.resetWorld();
    }
    public void close() {
        thrusterPlumes.close();
        simulationClock.reset();lastSimulation=previousSimulation=null;modelDisplay.close();SceneDepthPyramid.INSTANCE.close();ParticleBuffers.INSTANCE.clearDisplayResources();
        com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects.clear();
        com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualFrame.clear();
        com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualProbe.clear();
        frameCoordinator.abort();frameArmed=frameAttempted=false;
        resetMeasurements();
        com.iridium126.createmanaindustry.client.greattrick.sharedfate.SharedFateGpu.INSTANCE.close();
        com.iridium126.createmanaindustry.client.greattrick.partition.PartitionGpu.INSTANCE.close();
        com.iridium126.createmanaindustry.client.greattrick.SharedFateClient.clear();
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.close();
        if(CreateManaIndustry.HEX_ACTIVE)com.iridium126.createmanaindustry.client.hex.pattern.HexPatternService.close();
        com.iridium126.createmanaindustry.client.packages.authority.PackageAuthorityClient.closeAll("Particle engine closed",false);
            if(CreateManaIndustry.IRIS_ACTIVE)com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.close();
            if(CreateManaIndustry.IRIS_ACTIVE)com.iridium126.createmanaindustry.client.particles.shaderpack.CMIPackEntityMergeHook.invalidatePrograms();
            com.iridium126.createmanaindustry.client.packages.render.PackageRuntime.INSTANCE.close();
        try { particles.closeResources(); } finally { computeTimer.close();drawTimer.close(); }

    }

    private void resetMeasurements() {
        simulationClock.reset();lastSimulation=previousSimulation=null;modelDisplay.close();SceneDepthPyramid.INSTANCE.close();ParticleBuffers.INSTANCE.clearDisplayResources();
        computeTimer.close();drawTimer.close();externalHookGpuMs=0;profiler.reset();
        frameTiming=frameDetails=frameThrottle=cpuFallback=false;
        budgets.reset();
        ParticleDiagnostics.INSTANCE.close();
        com.iridium126.createmanaindustry.client.gpu.profile.GpuQueueAccounting.collecting(false);
        com.iridium126.createmanaindustry.client.gpu.profile.GpuQueueAccounting.collecting(ParticleDiagnostics.INSTANCE.enabled());
        com.iridium126.createmanaindustry.client.packages.feedback.PackageCpuDiagnostics.reset();
        if(CreateManaIndustry.HEX_ACTIVE)com.iridium126.createmanaindustry.client.hex.pattern.HexMetrics.close();
        if(CreateManaIndustry.IRIS_ACTIVE)
            com.iridium126.createmanaindustry.client.particles.shaderpack.CMIPackEntityMergeHook.resetMeasurements();
        if(CreateManaIndustry.IRIS_ACTIVE)
            com.iridium126.createmanaindustry.client.packages.render.PackageShaderHook.resetMeasurements();
    }

}
