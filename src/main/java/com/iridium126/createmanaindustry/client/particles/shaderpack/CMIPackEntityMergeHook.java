package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;

import com.iridium126.createmanaindustry.client.particles.engine.ModelShadowFrame;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackStatusReport;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackStatusReport.State;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleBuffers;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;

import com.mojang.blaze3d.systems.RenderSystem;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import com.iridium126.createmanaindustry.client.render.shaderpack.IrisWorldEffects;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL40;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.EntityType;
import com.iridium126.createmanaindustry.client.particles.engine.ModelShadowGpu;
import com.iridium126.createmanaindustry.client.particles.engine.ParticlePrograms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState;
import com.iridium126.createmanaindustry.client.packages.render.PackageDrawCulling;
import com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry;
import com.iridium126.createmanaindustry.client.packages.render.PackageRenderState;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;


/**
 * Draws MODEL particles and burner allays after block-entity submission,
 * while the opaque gbuffer is still active and before Iris snapshots depth.
 *
 * <p>The MODEL segments are drawn through a program MERGED into the active
 * shader pack's {@code gbuffers_entities} pipeline (see
 * {@link ShaderPackProgramCompiler}), so the pack consumes the merged output
 * exactly like a native entity's: Photon-family packs light the particles
 * through their deferred pass -- including the {@code material_mask = 40}
 * emission their entity vertex shaders apply at full block light, which our
 * injected full-bright lightmap deliberately triggers (that IS the vanilla
 * allay's "glowing eyes" treatment) -- while forward-lit packs shade us
 * in-fragment as usual.
 *
 * <p>Arbitration: a successful draw here latches
 * {@link ParticleRuntime#markHookModelDrawn()}, so the engine's AFTER_LEVEL
 * frame skips its own drawModels. When compilation fails the latch stays clear
 * and runFrame draws the MODEL segments itself on that plain path --
 * byte-for-byte the treatment every other particle type gets (sprites are
 * permanently on it per design freeze Q9).
 *
 * <p>The Iris mixin only calls this renderer with Iris installed (checked
 * in the mixin before this class is first touched).
 */
public final class CMIPackEntityMergeHook {
    private static final int GHOST_CULL_MIN_STORM_MEMBERS = 32_768;

    private static final ShaderPackProgramCompiler COMPILER = new ShaderPackProgramCompiler();

    private static final com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing MERGE_TIMER=
            new com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing(4,ms->com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.addExternalGpuMs(ms),(frame,generation,ms)->com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver.sample("draw.pack.merge",frame,generation,Double.NaN,ms));

    /** Uniform-location cache (program id -> name -> location). */
    private static boolean rebuildListenerRegistered = false;

    private static ModelShadowGpu MODEL_SHADOW;
    private static final PackageDrawCulling SHADOW_CULLING=new PackageDrawCulling();
    private static final Matrix4f shadowProjectionUpload=new Matrix4f(),shadowViewUpload=new Matrix4f(),shadowViewInverseUpload=new Matrix4f();
    private static final Matrix4f inverseUpload=new Matrix4f();
    private static final Matrix3f normalUpload=new Matrix3f();
    private static final float[] matrixWords=new float[16],normalWords=new float[9];
    private static final GpuPassTelemetry SHADOW_TIMING=new GpuPassTelemetry().named("draw.pack.model-shadow");
    private static final GpuPassTelemetry SHADOW_PREPARE=new GpuPassTelemetry().named("draw.pack.model-shadow.prepare");
    private static final GpuPassTelemetry SHADOW_DRAW=new GpuPassTelemetry().named("draw.pack.model-shadow.draw");
    private static final ModelMergeTelemetry DRAW_TIMING=new ModelMergeTelemetry();
    private static boolean timingEnabled,detailed;
    public static void measurementMode(boolean timing,boolean details) {
        if(timingEnabled!=timing||detailed!=details)MERGE_TIMER.close();
        timingEnabled=timing;detailed=details;SHADOW_TIMING.configure(timing,details);SHADOW_PREPARE.configure(details,details);SHADOW_DRAW.configure(details,details);DRAW_TIMING.configure(details);
    }
    /** A pack/options/viewport change starts a fresh, internally consistent profile window. */
    public static void restartMeasurementWindow(){
        MERGE_TIMER.close();SHADOW_TIMING.close();SHADOW_PREPARE.close();SHADOW_DRAW.close();DRAW_TIMING.close();
        SHADOW_TIMING.configure(timingEnabled,detailed);SHADOW_PREPARE.configure(detailed,detailed);SHADOW_DRAW.configure(detailed,detailed);DRAW_TIMING.configure(detailed);
    }
    public static void resetMeasurements(){MERGE_TIMER.close();SHADOW_TIMING.close();SHADOW_PREPARE.close();SHADOW_DRAW.close();DRAW_TIMING.close();timingEnabled=detailed=false;}
    public static void discardPendingMeasurements(){MERGE_TIMER.close();SHADOW_TIMING.discardPending();SHADOW_PREPARE.discardPending();SHADOW_DRAW.discardPending();DRAW_TIMING.discardPending();}
    public static String profilingReport(){return mergeReport(true);}
    public static String profilingSummary(){return mergeReport(false);}
    private static String mergeReport(boolean details){String draw=DRAW_TIMING.report(details);return draw+(SHADOW_TIMING.cpuSamples()==0?"":(draw.isEmpty()?"":"\n")+"MODEL shadow: "+(com.iridium126.createmanaindustry.client.particles.engine.ParticleDiagnostics.INSTANCE.timing(SHADOW_TIMING,details)));}
    private static GpuComputeState shadowComputeState;
    private static PackageRenderState shadowDrawState;
    private static final com.iridium126.createmanaindustry.client.gpu.state.GpuTextureBufferState mergedTboState=
            new com.iridium126.createmanaindustry.client.gpu.state.GpuTextureBufferState(
                    ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE,ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_COUNT - 1);
    public static void invalidateShadow(){if(MODEL_SHADOW!=null)MODEL_SHADOW.close();MODEL_SHADOW=null;SHADOW_TIMING.close();SHADOW_PREPARE.close();SHADOW_DRAW.close();MERGE_TIMER.close();DRAW_TIMING.close();DRAW_TIMING.configure(detailed);}
    public static void invalidatePrograms(){
        invalidateShadow();COMPILER.reset();com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.clear();
        var renderer=com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE;
        renderer.shaderPackPathStatus="self-drawn";renderer.shaderPackDepthStatus="pending";
        renderer.shaderPackShadowStatus="pending";renderer.shaderPackPermStatus="pending";renderer.shaderPackErrorStatus="";
    }
    private CMIPackEntityMergeHook() {}
    public static ShaderPackStatusReport.Section diagnostics(){
        var renderer=com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE;
        boolean current=COMPILER.currentSession();
        String error=current?(COMPILER.lastError().isEmpty()?renderer.shaderPackErrorStatus:COMPILER.lastError()):"";
        if(current&&!COMPILER.shadowLastError().isEmpty())error+=(error.isEmpty()?"":"; ")+"shadow: "+COMPILER.shadowLastError();
        else if(current&&renderer.shaderPackShadowStatus.startsWith("draw failed"))error+=(error.isEmpty()?"":"; ")+renderer.shaderPackShadowStatus;
        if(!ClientConfig.particleEnabled||!ClientConfig.shaderPackIntegration)error="";
        var state=!ClientConfig.particleEnabled||!ClientConfig.shaderPackIntegration?State.OFF:
                !current||COMPILER.pending()?State.PENDING:
                !COMPILER.isReady()||!error.isEmpty()?State.FALLBACK:
                State.ACTIVE;
        var atlas=com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas.ALLAY;
        return new ShaderPackStatusReport.Section("MODEL",state,
                !ClientConfig.particleEnabled?"disabled":ClientConfig.shaderPackIntegration&&current&&COMPILER.isReady()?"pack entity merge":"self-drawn",error,
                ShaderPackStatusReport.field("depth",current?renderer.shaderPackDepthStatus:"pending"),
                ShaderPackStatusReport.field("shadow",!ModelShadowFrame.casting()?"off (disabled)":current?renderer.shaderPackShadowStatus:"pending"),
                ShaderPackStatusReport.field("shadow casting",Boolean.toString(ModelShadowFrame.casting())),
                ShaderPackStatusReport.field("receiving",COMPILER.receiverStatus()),
                ShaderPackStatusReport.field("identity",current?"allay="+COMPILER.entityContext().allayId()+"; carrier=0":"pending"),
                ShaderPackStatusReport.field("atlas",atlas.width()+"x"+atlas.height()),
                ShaderPackStatusReport.field("blend",current?COMPILER.blendPlan().report():"pending"),
                ShaderPackStatusReport.field("optimization",current?COMPILER.optimizationReport():"pending"),
                ShaderPackStatusReport.field("shadow optimization",current?COMPILER.shadowOptimization():"pending"),
                ShaderPackStatusReport.field("feather",current?COMPILER.featherOptimization():"pending"),
                ShaderPackStatusReport.field("feather leaf sway",current?COMPILER.leafSwayStatus():"pending"),
                ShaderPackStatusReport.field("source program",current?COMPILER.sourceProgram():"pending"),
                ShaderPackStatusReport.field("programs",current&&COMPILER.isReady()?"body="+COMPILER.entitiesShader().getId()+"; carrier="+COMPILER.carrierShader().getId()+"; ghost="+COMPILER.ghostShader().getId():"pending"),
                ShaderPackStatusReport.field("generation",current?renderer.shaderPackPermStatus:"pending"));
    }

    // ------------------------------------------------------------------
    // Entry point (mixin, render thread)
    // ------------------------------------------------------------------

    /** Called after burner instance collection and before Iris snapshots world depth. */
    public static void render() {
        try(var diagnostic=com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages.begin("submission.pack.merge-whole")) {
        try(var accounting=com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.budgets.prepare()) {
            var scene = com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE;
            var publication = scene.publication();
            var anchored = com.iridium126.createmanaindustry.client.particles.engine.BurnerAllayGpu.INSTANCE;
            long token = scene.renderFrameToken();
            if (!scene.primaryLevelFrame() || com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame.auxiliary()
                    || !ClientConfig.shaderPackIntegration
                    || !IrisWorldEffects.shaderPackActive()
                    || !ClientConfig.particleEnabled)
                return;

            // beginHand also runs on idle frames. Build ahead of the first model or atlas upload.
            if (!COMPILER.currentSession() || COMPILER.pending()) {
                if (!ParticlePrograms.INSTANCE.ready() || ParticlePrograms.INSTANCE.needsRebuild()) return;
                try (var modelState = new ModelRenderState();
                     var targets = new com.iridium126.createmanaindustry.client.allaystorm.rift.SkyRenderState()) {
                    if (!ensureCompiledWithListener()) return;
                }
            }
            if (!COMPILER.isReady() || publication == null && !anchored.pending(token)
                    || !com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas.ALLAY.ready())
                return;
            var captured = CapturedRenderingState.INSTANCE;
            scene.prepareMainDraw(captured.getGbufferModelView(), captured.getGbufferProjection(), true);
            boolean combined = anchored.prepare(token, publication == null ? 0 : ParticleBuffers.INSTANCE.drawIndirectBuffer());
            if (publication == null && !combined) return;

            boolean timed=beginTimer(),succeeded=false;
            try(var drawState=new ModelRenderState();
                var state=new com.iridium126.createmanaindustry.client.allaystorm.rift.SkyRenderState();
                var materialState=com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState.withSamplerRange(net.irisshaders.iris.gl.IrisRenderSystem::bindSamplerToUnit,net.irisshaders.iris.gl.sampler.SamplerLimits.get().getMaxTextureUnits(),0,1,2,COMPILER.gtextureUnit(),COMPILER.ghostGtextureUnit(),COMPILER.carrierGtextureUnit())){
                mergedTboState.capture();
                try {
                    if (combined) anchored.captureTextureBinding();
                    drawEntities(publication, combined);
                    succeeded = true;
                } finally {
                    if (combined) anchored.restoreTextureBinding();
                    net.irisshaders.iris.gl.blending.BlendModeStorage.restoreBlend();
                    mergedTboState.restore();
                    if(timed)endTimer(succeeded);
                }
            }

            // Latch even when this frame's instance count is zero: skipping the
            // L0 drawModels then costs nothing (it would submit the same empty
            // commands), while a CPU-side per-type readback would be a stall.
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.markHookModelDrawn();
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackPathStatus = "pack entity merge (allayId="+COMPILER.entityContext().allayId()+", "+COMPILER.blendPlan().report()+", atlas="+com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas.ALLAY.width()+"x"+com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas.ALLAY.height()+")";
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackDepthStatus = "hardware (gbuffer)";
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackErrorStatus = "";
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackPermStatus = "gbuffer permutation age " + com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.lastFinalPermAgeFrames()
                    + "f (0 = this frame's cull)";
        } catch (RuntimeException | LinkageError e) {
            CreateManaIndustry.LOGGER.warn(CMILog.PARTICLES + "pack entity merge draw failed", e);
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackErrorStatus = String.valueOf(e);
        }
        }
    }

    private static boolean ensureCompiledWithListener() {
        if (!rebuildListenerRegistered) {
            rebuildListenerRegistered = true;
            COMPILER.setOnRebuild(com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms::clear);
        }
        return COMPILER.ensureCompiled();
    }

    // ------------------------------------------------------------------
    // Shadow track (S-track)
    // ------------------------------------------------------------------

    /**
     * Draws the MODEL segments into the active shadow map -- called from
     * {@code MixinIrisShadowRenderer} inside {@code renderShadows} at the same
     * spot iris-flw-compat uses for Flywheel content, right before Iris batches
     * its own buffered entity geometry ("draw entities"). Only the MODEL type
     * casts shadows; sprites stay shadow-free exactly like vanilla particles.
     *
     * <p>Fully contained: any failure here only means no particle shadows this
     * frame -- the gbuffer path and the plain fallback are untouched.
     */
    public static void renderShadow(Camera camera,Frustum frustum) {

        if(!ModelShadowFrame.casting()){
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus="off (disabled)";return;
        }
        if(frustum instanceof net.irisshaders.iris.shadows.frustum.CullEverythingFrustum){
            com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus="off (Iris rejected all entities)";return;
        }

        if(!com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.currentFrameReady()){com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus="current frame unavailable";return;}
        if(!ClientConfig.shaderPackIntegration||!IrisWorldEffects.shaderPackActive()||com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.publication()==null)return;
        if(!com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas.ALLAY.ready())return;
        try(var accounting=com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.budgets.prepare()){
            if(!PackageShadowPolicy.copy(frustum,SHADOW_CULLING)){com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus="unsupported shadow frustum: "+(frustum==null?"null":frustum.getClass().getName());return;}
            // The enclosing compute snapshot already restores the shadow pass resource bindings.
            if(shadowComputeState==null){shadowComputeState=new GpuComputeState();shadowDrawState=new PackageRenderState(false);}
            shadowComputeState.capture();
            try(var modelState=new ModelRenderState();var targetState=new ModelShadowRasterState()) {
            shadowDrawState.capture();
            try{
                if(!COMPILER.currentSession() || !COMPILER.isReady()){
                    com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus =
                            COMPILER.pending() || !COMPILER.currentSession() ? "pending" : "merge failed";
                    return;
                }
                if(!COMPILER.shadowReady()){com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus="no shadow track";return;}
                var gpu=ParticleBuffers.INSTANCE;
                if(MODEL_SHADOW==null||MODEL_SHADOW.capacity()!=gpu.capacity()||MODEL_SHADOW.carrierCapacity()!=gpu.carrierCapacity()){invalidateShadow();MODEL_SHADOW=new ModelShadowGpu(gpu.capacity(),gpu.carrierCapacity());}
                if(timingEnabled)com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.addExternalGpuMs(SHADOW_TIMING.poll());
                if(timingEnabled)SHADOW_TIMING.begin(true,detailed,com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.renderFrameToken(),com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.publication().generation());
                boolean shadowSucceeded=false;
                try{var scene=com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE;
                    if(detailed){SHADOW_PREPARE.poll();SHADOW_DRAW.poll();SHADOW_PREPARE.begin(true,true,scene.renderFrameToken(),scene.publication().generation());}
                    boolean prepared=false;
                    try{MODEL_SHADOW.starfall(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.committedBuffer(),com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec()-com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.timeSec());var p=ParticleSpace.display().local(camera.getPosition());MODEL_SHADOW.prepare(gpu.particleDrawBufferId(),gpu.particleDrawEmitterBufferId(),com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.publication().counter(),SHADOW_CULLING,
                        (float)p.x,(float)p.y,(float)p.z,EntityType.ALLAY.getWidth(),EntityType.ALLAY.getHeight(),(float)net.minecraft.world.entity.Entity.getViewScale(),com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec(),null,null,null,gpu.populationBufferId(com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.publication().generation()),com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.publication().generation());
                    scene.prepareParticleShadowPoses(MODEL_SHADOW.commands(),MODEL_SHADOW.instances());
                    prepared=true;}finally{SHADOW_PREPARE.end(prepared);}
                if(detailed)SHADOW_DRAW.begin(true,true,scene.renderFrameToken(),scene.publication().generation());boolean drawn=false;
                try{
                gpu.bindMergedTbos(ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE,gpu.particleDrawBufferId(),MODEL_SHADOW.instances());gpu.bindVao();GpuBindings.bind(GL40.GL_DRAW_INDIRECT_BUFFER,MODEL_SHADOW.commands());
                ShaderInstance shader=COMPILER.shadowShader();boolean applied=false;
                try(var textures=com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState.withSamplerRange(net.irisshaders.iris.gl.IrisRenderSystem::bindSamplerToUnit,net.irisshaders.iris.gl.sampler.SamplerLimits.get().getMaxTextureUnits(),0,1,2,COMPILER.shadowGtextureUnit())){
                    try{bindAtlas(COMPILER.shadowGtextureUnit());applied=true;GpuPrograms.applyExternal(shader);uploadShadowUniforms(shader.getId(),camera);setInt(shader.getId(),"cmi_ShadowPass",1);
                    targetState.begin(ShadowRenderer.RESOLUTION);
                    RenderSystem.disableBlend();bindAtlas(COMPILER.shadowGtextureUnit());
                    uploadSegmentMode(shader.getId(),0);gpu.drawModelCutout();uploadSegmentMode(shader.getId(),2);COMPILER.entityContext().upload(shader.getId(),true);gpu.drawModelCarrier();uploadSegmentMode(shader.getId(),0);COMPILER.entityContext().upload(shader.getId(),false);gpu.drawModelGhost();
                    }finally{if(applied)GpuPrograms.clearExternal(shader);}
                }
                drawn=true;}finally{SHADOW_DRAW.end(drawn);}
                shadowSucceeded=true;
                if(detailed)com.iridium126.createmanaindustry.client.particles.engine.ClientFrameCapture.INSTANCE.shadowSubmitted(scene.renderFrameToken(),scene.displayPublicationId(),scene.publication().generation(),MODEL_SHADOW.commands());
                }finally{SHADOW_TIMING.end(shadowSucceeded);}
                com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus="active (current frame, age=0)";
            }finally{
                shadowDrawState.restoreVanillaState();
                shadowDrawState.restore();
            }
            } finally {shadowComputeState.restore();}
        }catch(RuntimeException|LinkageError error){com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus="draw failed: "+error;CreateManaIndustry.LOGGER.warn(CMILog.PARTICLES + "current-frame model shadow failed",error);}
    }

    /**
     * Shadow-pass uniform refresh: same protocol as the gbuffer segments except
     * the matrices come from Iris's shadow camera. The vertex INPUT SPACE is the
     * same camera-relative level space as the gbuffer pass: ShadowMatrices.
     * createModelViewMatrix bakes NO camera translation into MODELVIEW -- only
     * the sub-grid snap remainder -- while native geometry arrives relative to
     * the UNSHIFTED camera position (entities via pose translation, terrain via
     * per-section offsets). So cmi_CameraPos here feeds exactly what the gbuffer
     * path feeds, and our vertex main needs no shadow variant at all.
     */
    private static void uploadShadowUniforms(int progId,Camera camera) {
        setInt(progId,"cmi_FeatherPass",0);setInt(progId,"cmi_LodPass",0);
        Matrix4f projection = shadowProjectionUpload.set(ShadowRenderer.PROJECTION);
        Matrix4f modelView = shadowViewUpload.set(ShadowRenderer.MODELVIEW);
        uploadIrisMatrices(progId, projection, modelView);
        uploadNeutralEntityUniforms(progId);
        var camPos = camera.getPosition();
        var localCamera = ParticleSpace.display().local(camPos);
            setFloat3(progId, "cmi_CameraPos", (float) localCamera.x, (float) localCamera.y, (float) localCamera.z);
        setFloat(progId, "cmi_FadeDist", (float) ClientConfig.particleFadeDistance);
        // the shared simulation clock — without it the wave-claim window test
        // (chunks/allay_storm.glsl) never fires and swords drop out of shadows
        setFloat(progId, "uTimeSec", com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec());
        // Round-trip insurance for packs whose merged program is the plain
        // terrain-fallback shadow variant (no shadow_entities source): its
        // vertex stage routes positions through the NAMED matrices
        // shadowModelView/shadowModelViewInverse/cameraPosition. Push them to
        // agree with OUR uploads so the round-trip stays exact regardless of
        // how Iris's uniform updaters behave during an external apply(). All
        // three are unused by the entities variant -- locations read -1.
        setMat(progId, "shadowModelView", modelView);
        setMat(progId, "shadowModelViewInverse", shadowViewInverseUpload.set(modelView).invert());
        setFloat3(progId, "cameraPosition", (float) camPos.x, (float) camPos.y, (float) camPos.z);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindTexture(ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE+4);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindPose(progId);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindRenderClock(progId,com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec()-com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.timeSec());
        ParticleBuffers.INSTANCE.bindAllayAnimation(progId);
        setInt(progId,"uStarfallEnabled",com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.committedBuffer()>0?1:0);
        uploadStormItemUniforms(progId);
    }

    /** Read-only capture metadata; does not compile programs or query GL state. */
    public static String performanceShadowPath(){
        return "casting="+com.iridium126.createmanaindustry.client.render.scene.ParticleRenderer.INSTANCE.shaderPackShadowStatus
                +"; receiving="+COMPILER.receiverStatus();
    }

    // ------------------------------------------------------------------
    // Draw
    // ------------------------------------------------------------------

    private static void drawEntities(com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication publication,
                                     boolean combined) {
        var gpu = ParticleBuffers.INSTANCE;
        var anchored = com.iridium126.createmanaindustry.client.particles.engine.BurnerAllayGpu.INSTANCE;

        int order=publication==null?-1:publication.permutation();
        int bodyOrder=com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.bodyOrder(order);
        bindOrder(gpu,bodyOrder);
        gpu.bindDrawIndirect();

        // Cutout segment: native solid-entity treatment -- no blending, depth
        // writes everywhere (early-Z feeder for later passes). The program
        // inherits the pack's entity directives wholesale.
        ShaderInstance shader = COMPILER.entitiesShader();
        try {applyPackProgram(shader, COMPILER.gtextureUnit());
        int progId = shader.getId();
        com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.gpuParticleMotion(progId, gpu);
        uploadSegmentUniforms(progId);
        // Nearest-first cutout: early-Z rejects occluded fragments before the
        // pack's fragment shader runs -- the dense-swarm fragment-pressure fix.
        uploadSegmentMode(progId, 1);
        RenderSystem.enableDepthTest();
        GL11.glEnable(GL11.GL_CULL_FACE);
        if(!net.irisshaders.iris.gl.blending.BlendModeStorage.isBlendLocked())RenderSystem.disableBlend();
        // Pack-enforced blending must keep the original ordering.
        if (bodyOrder!=order && (GL11.glIsEnabled(GL11.GL_BLEND) || COMPILER.writesFragmentDepth()))
            bindOrder(gpu,order);
        RenderSystem.depthMask(true);
        bindAtlas(COMPILER.gtextureUnit());
        DRAW_TIMING.begin(ModelMergeTelemetry.Segment.BODY);boolean bodyDrawn=false;
        try {
            // Coarse 2x2 shading for the cutout draw (ordinary + anchored bodies). A
            // pack whose entity fragment writes gl_FragDepth keeps 1x1, as the LOD
            // composite does: coarse shading exports one depth per 2x2 block.
            if(!COMPILER.writesFragmentDepth())com.iridium126.createmanaindustry.client.particles.engine.ModelShadingRate.INSTANCE.begin();
            try {
                if (combined) anchored.drawBody();
                else gpu.drawModelCutout();
            } finally {
                com.iridium126.createmanaindustry.client.particles.engine.ModelShadingRate.INSTANCE.end();
            }
            bodyDrawn = true;
        } finally { DRAW_TIMING.end(ModelMergeTelemetry.Segment.BODY, bodyDrawn); }
        var feather=com.iridium126.createmanaindustry.client.particles.engine.AllayFeatherGpu.INSTANCE;
        if(publication != null && feather.generation()==publication.generation()){
            DRAW_TIMING.begin(ModelMergeTelemetry.Segment.FEATHER);boolean featherDrawn=false;
            try{feather.drawMerged(progId);featherDrawn=true;}finally{DRAW_TIMING.end(ModelMergeTelemetry.Segment.FEATHER,featherDrawn);}
        }
        bindSharedResources(gpu, publication);gpu.bindDrawIndirect();
        var lod=com.iridium126.createmanaindustry.client.particles.engine.StormLodGpu.INSTANCE;
        var captured=CapturedRenderingState.INSTANCE;
        if(publication != null && com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.currentFrameReady())lod.drawNative(publication.generation(),captured.getGbufferModelView(),captured.getGbufferProjection(),projection->{
            uploadIrisMatrices(progId,projection,captured.getGbufferModelView());
            com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.gpuLodMotion(progId, captured.getGbufferProjection(), projection);
            lod.bindNative();
            setMat(progId,"cmi_LodInverseView",inverseUpload.set(captured.getGbufferModelView()).invert());
            RenderSystem.enableDepthTest();RenderSystem.depthMask(true);RenderSystem.disableCull();
            setInt(progId,"cmi_LodPass",1);DRAW_TIMING.begin(ModelMergeTelemetry.Segment.LOD1);boolean lod1Drawn=false;
            try{lod.drawBody();lod1Drawn=true;}finally{DRAW_TIMING.end(ModelMergeTelemetry.Segment.LOD1,lod1Drawn);}
            setInt(progId,"cmi_LodPass",2);DRAW_TIMING.begin(ModelMergeTelemetry.Segment.LOD2);boolean lod2Drawn=false;
            try{lod.drawPixel();lod2Drawn=true;}finally{DRAW_TIMING.end(ModelMergeTelemetry.Segment.LOD2,lod2Drawn);}
        });
        if(publication != null && COMPILER.carrierShader()==shader){
            gpu.beginBindings();bindSharedResources(gpu, publication);gpu.bindDrawIndirect();uploadSegmentUniforms(progId);
            drawCarrier(gpu,progId,COMPILER.gtextureUnit());
        }
        }finally{GpuPrograms.clearExternal(shader);}
        // A separate apply is necessary only for a distinct neutral specialization.
        ShaderInstance carrier=COMPILER.carrierShader();
        if(publication != null && carrier!=shader){
            gpu.beginBindings();bindSharedResources(gpu, publication);gpu.bindDrawIndirect();
            try {
                applyPackProgram(carrier, COMPILER.carrierGtextureUnit());
                int progId = carrier.getId();
                com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.gpuParticleMotion(progId, gpu);
                uploadSegmentUniforms(progId);
                drawCarrier(gpu, progId, COMPILER.carrierGtextureUnit());
            } finally {
                GpuPrograms.clearExternal(carrier);
            }
        }

        // Native MRT blend directives keep encoded metadata as overwrite outputs.
        // Packs without an attachment contract retain the legacy alpha fallback.
        boolean guarded = publication != null && COMPILER.culledGhost() != null &&
                com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.stormGhostCount()
                        >= GHOST_CULL_MIN_STORM_MEMBERS;
        try (var bindings = guarded ? new com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState(
                net.irisshaders.iris.gl.IrisRenderSystem::bindSamplerToUnit,
                ShaderPackProgramCompiler.GHOST_DEPTH_UNIT, COMPILER.culledAtlas()) : null) {
            drawGhost(combined, guarded);
        }

        RenderSystem.depthMask(true);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        GL30.glBindVertexArray(0);
        GpuBindings.program(0);

        gpu.unbindMergedTbos(ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE);
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
    }

    private static void drawGhost(boolean combined, boolean guarded) {
        var gpu = ParticleBuffers.INSTANCE;
        var anchored = com.iridium126.createmanaindustry.client.particles.engine.BurnerAllayGpu.INSTANCE;
        ShaderInstance ghost = guarded ? COMPILER.culledGhost() : COMPILER.ghostShader();
        int atlas = guarded ? COMPILER.culledAtlas() : COMPILER.ghostGtextureUnit();
        try {applyPackProgram(ghost, atlas);
        int progId = ghost.getId();
        com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.gpuParticleMotion(progId, gpu);
        uploadSegmentUniforms(progId);
        // Ghost keeps forward reads: back-to-front order is load-bearing for
        // correct translucent compositing of overlapping shells.
        uploadSegmentMode(progId, 0);
        RenderSystem.enableDepthTest();
        GL11.glEnable(GL11.GL_CULL_FACE);
        if(!COMPILER.blendPlan().nativeAttachments()&&!net.irisshaders.iris.gl.blending.BlendModeStorage.isBlendLocked()){
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        }
        RenderSystem.depthMask(true);
        bindAtlas(atlas);
        DRAW_TIMING.begin(ModelMergeTelemetry.Segment.GHOST);boolean ghostDrawn=false;
        try {
            if (guarded) {
                int depth = COMPILER.ghostDepth.capture();
                if (depth != 0) {
                    int unit = ShaderPackProgramCompiler.GHOST_DEPTH_UNIT;
                    org.lwjgl.opengl.GL33.glBindSampler(unit, 0);
                    org.lwjgl.opengl.GL45.glBindTextureUnit(unit, depth);
                }
                setInt(progId, "cmi_GhostCull", depth != 0 ? 1 : 0);
            }
            if (combined) anchored.drawGhost();
            else gpu.drawModelGhost();
            ghostDrawn = true;
        } finally { DRAW_TIMING.end(ModelMergeTelemetry.Segment.GHOST, ghostDrawn); }
        }finally{GpuPrograms.clearExternal(ghost);}

    }

    private static void drawCarrier(ParticleBuffers gpu,int program,int textureUnit){
        uploadSegmentMode(program,2);COMPILER.entityContext().upload(program,true);bindAtlas(textureUnit);
        RenderSystem.enableDepthTest();RenderSystem.depthMask(true);
        if(!net.irisshaders.iris.gl.blending.BlendModeStorage.isBlendLocked())RenderSystem.disableBlend();
        DRAW_TIMING.begin(ModelMergeTelemetry.Segment.CARRIER);boolean success=false;
        try{
            if(!COMPILER.writesFragmentDepth())com.iridium126.createmanaindustry.client.particles.engine.ModelShadingRate.INSTANCE.begin();
            try{gpu.drawModelCarrier();success=true;}
            finally{com.iridium126.createmanaindustry.client.particles.engine.ModelShadingRate.INSTANCE.end();}
        }finally{DRAW_TIMING.end(ModelMergeTelemetry.Segment.CARRIER,success);}
    }

    /**
     * Per-program uniform refresh for one merged segment: the iris_* matrices
     * are NOT refreshed outside Iris's own draw stream, so supply the current
     * gbuffer matrices ourselves, then publish this segment's entity context.
     */
    private static void uploadSegmentUniforms(int progId) {
        var captured=CapturedRenderingState.INSTANCE;
        uploadIrisMatrices(progId,captured.getGbufferProjection(),captured.getGbufferModelView());
        uploadNeutralEntityUniforms(progId);
        uploadCmiUniforms(progId);
    }

    private static void setMat(int progId, String name, Matrix4f m) {
        int l = loc(progId, name);
        if (l >= 0)
            GL20.glUniformMatrix4fv(l, false, m.get(matrixWords));
    }

    private static void bindSharedResources(ParticleBuffers gpu,
            com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication publication) {
        // Merged programs read particle data through TBO views pinned to fixed
        // texture units; plain sampler declarations survive every in-game pass
        // where interface blocks demonstrably do not.
        bindOrder(gpu,publication==null?-1:publication.permutation());
    }

    private static void bindOrder(ParticleBuffers gpu,int permId) {
        gpu.bindMergedTbos(ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE,
                gpu.particleDrawBufferId(),
                permId >= 0 ? permId : gpu.sortBuffer(0));
        gpu.bindVao();
    }

    /**
     * Iris supplies {@code entityId}/{@code entityColor} only during its own
     * entity stream; outside it they hold stale values from the last rendered
     * entity. Replace them with the effective allay identity and actual atlas
     * dimensions after apply; held items switch to a separate neutral identity.
     */
    private static void uploadNeutralEntityUniforms(int progId) {
        COMPILER.entityContext().upload(progId,false);
        var atlas=com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas.ALLAY;
        int size=loc(progId,"atlasSize");if(size>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current2i(size,atlas.width(),atlas.height());
        size=loc(progId,"gtextureSize");if(size>=0)com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current2i(size,atlas.width(),atlas.height());
    }

    private static void uploadIrisMatrices(int progId, Matrix4fc projection, Matrix4fc modelView) {
        int projLoc = GpuUniforms.loc(progId, "iris_ProjMat");
        if (projLoc >= 0)
            GL20.glUniformMatrix4fv(projLoc, false, projection.get(matrixWords));
        int mvLoc = GpuUniforms.loc(progId, "iris_ModelViewMat");
        if (mvLoc >= 0)
            GL20.glUniformMatrix4fv(mvLoc, false, modelView.get(matrixWords));
        int normalLoc = GpuUniforms.loc(progId, "iris_NormalMat");
        if (normalLoc >= 0) {
            normalUpload.set(inverseUpload.set(modelView).invert().transpose());
            GL20.glUniformMatrix3fv(normalLoc, false, normalUpload.get(normalWords));
        }
    }

    private static void uploadCmiUniforms(int progId) {
        setInt(progId,"cmi_FeatherPass",0);
        setInt(progId,"cmi_LodPass",0);
        setInt(progId,"cmi_ShadowPass",0);
        var camPos = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        var localCamera = ParticleSpace.display().local(camPos);
            setFloat3(progId, "cmi_CameraPos", (float) localCamera.x, (float) localCamera.y, (float) localCamera.z);
        setFloat(progId, "cmi_FadeDist", (float) ClientConfig.particleFadeDistance);
        setFloat(progId, "uTimeSec", com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec());
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindTexture(ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE+4);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindPose(progId);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindRenderClock(progId,com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec()-com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.timeSec());
        ParticleBuffers.INSTANCE.bindAllayAnimation(progId);
        setInt(progId,"uStarfallEnabled",com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.committedBuffer()>0?1:0);
        uploadStormItemUniforms(progId);
    }

    /**
     * Held-item uniforms (mirror of the engine's uploadStormItemUniforms): the
     * dive-wave staging feeding the carrier predicate and sword tier, plus the
     * per-tier atlas UV rects. Same names and staging the self-drawn model.vsh
     * consumes; cheap on stormless frames.
     */
    private static void uploadStormItemUniforms(int progId) {
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.uploadUniforms(progId);
    }

    /**
     * Segment-selection uniforms shared by every merged program variant. The
     * metadata slot index sits BEHIND the held-item carrier region (index ==
     * capacity + CARRIER_CAP, read from the live buffer sizing rather than
     * config so the two can never drift), and {@code cmi_CarrierBase} is the
     * carrier region's fixed base (== capacity); {@code segmentMode} selects
     * the vertex-stage instance resolution: 0 = ghost (forward), 1 = cutout
     * (nearest-first reversed read, see the reversed-read comment in the
     * merged vertex source), 2 = held-item carrier region (forward, exact
     * count).
     */
    private static void uploadSegmentMode(int progId,  int segmentMode) {
        setInt(progId, "cmi_MetaSlot", ParticleBuffers.INSTANCE.metaSlotIndex());
        setInt(progId, "cmi_CarrierBase", ParticleBuffers.INSTANCE.carrierBase());
        setInt(progId, "cmi_SegmentMode", segmentMode);
    }

    private static void applyPackProgram(ShaderInstance shader, int atlasUnit) {
        bindAtlas(atlasUnit);
        GpuPrograms.applyExternal(shader);
        COMPILER.blendPlan().applyAttachmentState();
    }

    /** The pack fragment samples the entity texture through its gtexture sampler. */
    private static void bindAtlas( int unit) {
        if (unit < 0)
            return;
        int texture=com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlas.ALLAY.textureId();
        if(texture<=0)return;
        RenderSystem.setShaderTexture(0,texture);
        com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState.bind(unit,texture);
    }

    // ------------------------------------------------------------------
    // Timer ring (never blocks)
    // ------------------------------------------------------------------

    private static boolean beginTimer() {
        var scene=com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE;
        return timingEnabled&&MERGE_TIMER.begin(true,scene.renderFrameToken(),scene.publication()==null?-1:scene.publication().generation());
    }

    private static void endTimer(boolean publish) {MERGE_TIMER.end(publish);}

    // ------------------------------------------------------------------
    // Uniform helpers
    // ------------------------------------------------------------------

    private static int loc(int prog, String name) {
        return com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(prog,name);
    }

    private static void setInt(int prog, String name, int v) {
        int l = loc(prog, name);
        if (l >= 0) com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1i(l, v);
    }

    private static void setFloat(int prog, String name, float v) {
        int l = loc(prog, name);
        if (l >= 0) com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current1f(l, v);
    }

    private static void setFloat3(int prog, String name, float x, float y, float z) {
        int l = loc(prog, name);
        if (l >= 0) com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current3f(l, x, y, z);
    }

    private static void setFloat4(int prog, String name, float x, float y, float z, float w) {
        int l = loc(prog, name);
        if (l >= 0) com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.current4f(l, x, y, z, w);
    }

    private static void setFloatArray(int prog, String name, float[] values) {
        int l = loc(prog, name);
        if (l >= 0 && values != null && values.length > 0)
            GL20.glUniform1fv(l, values);
    }
}
