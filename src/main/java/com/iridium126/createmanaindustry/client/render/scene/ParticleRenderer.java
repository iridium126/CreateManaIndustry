package com.iridium126.createmanaindustry.client.render.scene;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;
import com.iridium126.createmanaindustry.client.particles.engine.*;

import java.util.Set;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.greattrick.sharedfate.SharedFateGpu;
import com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime;
import com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.world.phys.Vec3;
import com.iridium126.createmanaindustry.client.packages.render.PackageRuntime;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState;
import static com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.*;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

/** Actual generic particle GPU draw passes and Iris arbitration. */
public final class ParticleRenderer {
        private GpuComputeState irisDrawBindings;
        private final com.iridium126.createmanaindustry.client.gpu.state.GpuTextureBufferState poseTboState=
                new com.iridium126.createmanaindustry.client.gpu.state.GpuTextureBufferState(15, 1);
        public void draw(ParticleRenderFrame frame,com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication publication,Camera camera, Matrix4fc view, Matrix4fc projectionMatrix,com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing drawTimer) {
            if(frame!=null && frame.generation()!=publication.generation())throw new IllegalStateException("Stale particle draw input");
            boolean sceneParticles=frame!=null&&(frame.aliveEstimate()>0||frame.entryCount()>0||PackageRuntime.INSTANCE.populated());
            boolean lodFallback=publication!=null&&StormLodGpu.INSTANCE.needsFallback(publication.generation());
            boolean anchoredFallback=!hookModelsDrawn&&BurnerAllayGpu.INSTANCE.pending(ClientGpuScene.INSTANCE.renderFrameToken());
            if(!sceneParticles&&!lodFallback&&!anchoredFallback){
                hookModelsDrawn=false;
                gpu.endBindings();
                return;
            }
            boolean iris=CreateManaIndustry.IRIS_ACTIVE&&dev.engine_room.flywheel.lib.util.ShadersModHelper.isShaderPackInUse();
            if(iris){
                if(irisDrawBindings==null)irisDrawBindings=new GpuComputeState(false,true);
                irisDrawBindings.capture();
            }
            try {
                drawOwned(frame,publication,camera,view,projectionMatrix,drawTimer,sceneParticles,lodFallback,anchoredFallback);
            } finally {
                if(iris)irisDrawBindings.restore();
            }
        }

        private void drawOwned(ParticleRenderFrame frame,com.iridium126.createmanaindustry.client.gpu.frame.GpuFrameCoordinator.Publication publication,Camera camera, Matrix4fc view, Matrix4fc projectionMatrix,com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing drawTimer,
                               boolean sceneParticles,boolean lodFallback,boolean anchoredFallback) {
            this.frame=frame;
            gpu.beginBindings();
            poseTboState.capture();
            boolean queryActive = false;
            // Units 1 and 2 carry vanilla's overlay and lightmap samplers. Raw unbinds here would
            // leave GlStateManager's per-unit cache stale, so the next ShaderInstance.apply() skips
            // rebinding and the hand samples an unbound texture.
            try (var textures = new com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState(1, 2)) {
                if (drawTimer!=null&&drawTimer.begin(true,ClientGpuScene.INSTANCE.renderFrameToken(),publication.generation()))
                    queryActive = true;

                if (lodFallback) {
                    ParticleDiagnostics.INSTANCE.mark("draw_storm_lod");
                    StormLodGpu.INSTANCE.fallback(publication.generation(),view,projectionMatrix);
                    gpu.beginBindings();
                }

                // Repeat of the compute section's empty-guard from the handoff
                // values: nothing alive and nothing spawned skips vertex work while
                // keeping bindings correct for a valid buffer anyway.
                if (sceneParticles) {
                    ParticleDiagnostics.INSTANCE.mark("draw_opaque");
                    drawPass(1, view, projectionMatrix, camera);
                    AllayFeatherGpu.INSTANCE.draw(publication.generation(),view,projectionMatrix,camera);gpu.beginBindings();
                    ParticleDiagnostics.INSTANCE.mark("draw_packages");
                    PackageRuntime.INSTANCE.drawPackages(view,projectionMatrix,camera,publication);gpu.beginBindings();
                    ParticleDiagnostics.INSTANCE.mark("draw_models");
                    if (hookModelsDrawn) {
                        // The pack entity merge hook drew the MODEL segments earlier
                        // this frame against the freshly promoted permutation;
                        // skipping ours prevents a double-draw (render arbitration).
                    } else {
                        drawModels(view, projectionMatrix, camera, true);
                    }
                    if (frame.sorted()) {
                        ParticleDiagnostics.INSTANCE.mark("draw_alpha");
                        drawPass(2, view, projectionMatrix, camera);
                    }
                    ParticleDiagnostics.INSTANCE.mark("draw_hex");
                    if(CreateManaIndustry.HEX_ACTIVE)com.iridium126.createmanaindustry.client.hex.pattern.HexPatternService.drawWorld();
                    ParticleDiagnostics.INSTANCE.mark("draw_additive");
                    drawPass(0, view, projectionMatrix, camera);
                    ParticleDiagnostics.INSTANCE.mark("draw_cleanup");
                } else if (anchoredFallback) {
                    drawModels(view, projectionMatrix, camera, false);
                }

                // Clear the merge-hook arbitration latch at the DRAW TAIL: the hook
                // fires mid-renderLevel — between our two phases within one frame —
                // and will set it again before endFrame's skip-check below runs.
                hookModelsDrawn = false;


                if (queryActive) {
                    drawTimer.end(true);
                    queryActive = false;
                }
            } finally {
                if (queryActive) {
                    // Same partial-bracket discipline as the compute phase.
                    try {
                        drawTimer.end(false);
                    } catch (RuntimeException | LinkageError ignoredCleanup) {
                        // context is going away; nothing further to do
                    }
                }
                try {
                    com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(0);
                    GL30.glBindVertexArray(0);
                } catch (RuntimeException | LinkageError ignoredCleanup) {
                    // see above
                }
                try {
                    // This clears the particle storage namespace. The Iris boundary
                    // must restore the pack's persistent bindings immediately after it.
                    gpu.unbindShaders();
                } catch (RuntimeException | LinkageError ignoredCleanup) {
                    // see above
                }
                try {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                    GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
                } catch (RuntimeException | LinkageError ignoredCleanup) {
                    // see above
                }
                try {
                    RenderSystem.depthMask(true);
                    RenderSystem.defaultBlendFunc();
                    RenderSystem.disableBlend();
                } catch (RuntimeException | LinkageError ignoredCleanup) {
                    // see above
                }
                poseTboState.restore();
            }
        }

        /** All package box/rig mesh groups share one indirect multi-draw submission. */

        /**
         * Body, held-item carriers and translucent cloak/wings share one element multi-draw,
         * or two while the MODEL shading rate is active (the ghost segment stays outside the
         * rate at 1x1). Disjoint index ranges select vertex partId; each command reads its own permutation
         * partition. All segments blend and write depth, preserving the existing ghost
         * occlusion semantics. Indexed MODEL geometry and package vertex attributes currently
         * use different programs/VAOs, so they require separate submissions.
         */
        private void drawModels(Matrix4fc view, Matrix4fc projectionMatrix, Camera camera, boolean ordinary) {
            int prog = programs.modelRender();
            if (prog == 0)
                return;
            var anchored = BurnerAllayGpu.INSTANCE;
            long frameToken = ClientGpuScene.INSTANCE.renderFrameToken();
            boolean combined = anchored.prepare(frameToken,
                    ordinary ? gpu.drawIndirectBuffer() : 0);
            if (!ordinary && !combined) return;
            com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(prog);
            BurnerAllayGpu.setSampler(prog);
            com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bind(prog,false);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindRenderClock(prog,com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec()-com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.timeSec());
            setFloatUniform(prog,"uTimeSec",ClientGpuScene.INSTANCE.displayTimeSec());
            gpu.bindModelDrawInputs(ordinary ? mainPermutation() : gpu.sortBuffer(0));
            gpu.bindAllayAnimation(prog);

            setMat4Uniform(prog, "ModelViewMat", view);
            setMat4Uniform(prog, "ProjMat", projectionMatrix);
            Vec3 pos = ParticleSpace.display().local(camera.getPosition());
            setFloatUniform(prog, "uCamPos", (float) pos.x, (float) pos.y, (float) pos.z);
            setFloatUniform(prog, "uFadeDist", (float) ClientConfig.particleFadeDistance);
            setFloatUniform(prog, "uTimeSec", ClientGpuScene.INSTANCE.displayTimeSec());
            // fixed base of the held-item carrier region inside the sort buffer
            setUIntUniform(prog, "uCarrierBase", gpu.carrierBase());
            // metadata tail slot of the SAME sort buffer: carries this
            // generation's exact MODEL count for model.vsh's nearest-first
            // cutout read, so the reversed index can never mix generations.
            setIntUniform(prog, "cmi_MetaSlot", gpu.metaSlotIndex());
            uploadStormItemUniforms(prog);
            allayAtlas.bind(1);
            setIntUniform(prog, "uSprite", 1);

            RenderSystem.enableDepthTest();
            GL11.glEnable(GL11.GL_CULL_FACE); // double-wound faces stay visible from both sides
            // blend enabled for both segments (the opaque fsh outputs alpha 1.0,
            // so blending is a no-op there); BOTH write depth — opaque by
            // definition, translucent so ghosts occlude later translucent draws
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            RenderSystem.depthMask(true);

            com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.gpuParticleMotion(prog, gpu);
            if (combined) {
                anchored.captureTextureBinding();
                try {
                    if (ModelShadingRate.INSTANCE.begin()) {
                        // Two multi-draws: the cutout + anchored body + held item commands
                        // (0..2) under the coarse rate, both ghosts (3..4) at 1x1. Without
                        // the rate the same five commands stay one multi-draw, so hardware
                        // without GL_NV_shading_rate_image pays nothing for the split.
                        try {
                            anchored.drawCutoutAndCarrier();
                        } finally {
                            ModelShadingRate.INSTANCE.end();
                        }
                        anchored.drawGhost();
                    } else {
                        anchored.drawAll();
                    }
                } catch (RuntimeException | LinkageError failure) {
                    if (anchored.pending(frameToken)) throw failure;
                    combined = false;
                } finally {
                    anchored.restoreTextureBinding();
                }
            }
            if (!combined && ordinary) {
                gpu.bindDrawIndirect();
                if (ModelShadingRate.INSTANCE.begin()) {
                    // The coarse rate covers the cutout + carrier draws (commands
                    // 2/3); the ghost draw (command 4) keeps 1x1. The scope is per
                    // DRAW, not per blend class: on this self-drawn path model.vsh
                    // keys the class off partId, so wing rects the bake placed in
                    // the cutout segment are blended AND coarsened.
                    try {
                        gpu.drawModelSegments(ModelShadingRate.INSTANCE::end);
                    } finally {
                        ModelShadingRate.INSTANCE.end();
                    }
                } else {
                    gpu.drawModelSegments();
                }
            }

            RenderSystem.depthMask(true);
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableBlend();
            com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(0);
            GL30.glBindVertexArray(0);
        }

        /**
         * Held-item uniforms for a MODEL vertex program (self-drawn or merged):
         * the wave staging (carrier predicate + tier — the same arrays update.comp
         * steers with) and the per-tier atlas UV rects. Cheap on stormless frames
         * (zeroed staging); the UV table is a constant of the atlas layout.
         */
        private void uploadStormItemUniforms(int prog) {
            com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bind(prog,false);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindRenderClock(prog,com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec()-com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.timeSec());
            com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.uploadUniforms(prog);
            setVec4ArrayUniform(prog, "uHeldItemUV", com.iridium126.createmanaindustry.client.particles.engine.HeldItemGeometry.uvTable());
        }

        /**
         * Draws one billboard bucket: 0 = additive (soft circle, unsorted, drawn
         * LAST), 1 = OPAQUE cutout sprite (depth write, unsorted), 2 = ALPHA
         * blended sprite (walks the sprite partition of the type-partitioned
         * sort array, offset by the exact model count from cmd[IDX_CNT_MODELOP];
         * no depth write). Bucket 1 runs before every blended pass so its depth
         * writes feed early-Z; buckets 0/2 never write depth.
         */
        private void drawPass(int mode,
                Matrix4fc view, Matrix4fc projectionMatrix, Camera camera) {
            boolean textured = mode != 0;
            int prog = textured ? programs.texturedRender() : programs.render();
            if (prog == 0)
                return;
            com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(prog);
            com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bind(prog,false);
        com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.INSTANCE.bindRenderClock(prog,com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.displayTimeSec()-com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.timeSec());
            setFloatUniform(prog,"uTimeSec",ClientGpuScene.INSTANCE.displayTimeSec());
            gpu.bindBillboardDrawInputs(mode, mainPermutation());
            sharedFate.bindDrawInputs();

            setMat4Uniform(prog, "ModelViewMat", view);
            setMat4Uniform(prog, "ProjMat", projectionMatrix);

            Vec3 pos = ParticleSpace.display().local(camera.getPosition());
            Vector3f up = camera.getUpVector();
            Vector3f left = camera.getLeftVector();
            setFloatUniform(prog, "uCamPos", (float) pos.x, (float) pos.y, (float) pos.z);
            setFloatUniform(prog, "uCamRight", -left.x, -left.y, -left.z);
            setFloatUniform(prog, "uCamUp", up.x, up.y, up.z);

            if (textured) {
                spriteAtlas.bind(1);
                setIntUniform(prog, "uSprite", 1);
                setIntUniform(prog, "uMode", mode == 1 ? 1 : 0);
                // unit 2: the real vanilla lightmap — combat OPAQUE particles turn
                // their spawn-time packed light into a lightmap sample (header
                // lightMode); LightTexture keeps its registered path private, hence
                // the accesstransformer entry
                LightTexture light = Minecraft.getInstance().gameRenderer.lightTexture();
                if (light != null) {
                    AbstractTexture lightTex = Minecraft.getInstance().getTextureManager()
                            .getTexture(light.lightTextureLocation);
                    GL13.glActiveTexture(GL13.GL_TEXTURE2);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, lightTex.getId());
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                }
                setIntUniform(prog, "uLightmap", 2);
            } else {
                setFloatUniform(prog, "uGlow", 1.0f);
                setFloatUniform(prog, "uManaCoreNearFade", ClientConfig.manaBeamCoreNearFade ? 1.0f : 0.0f);
            }
            setFloatUniform(prog, "uFadeDist", (float) ClientConfig.particleFadeDistance);

            RenderSystem.enableDepthTest();
            if (mode == 1) {
                // OPAQUE cutout: no blending, depth writes — order-independent
                RenderSystem.disableBlend();
                RenderSystem.depthMask(true);
            } else {
                RenderSystem.enableBlend();
                if (mode == 2)
                    RenderSystem.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                            GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
                else
                    RenderSystem.blendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ONE);
                RenderSystem.depthMask(false);
            }

            com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.gpuParticleMotion(prog, gpu);
            if(!com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver.active())
                gpu.drawIndirect(mode==0?0:mode==1?1:5);
            else if (mode == 0)
                com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages.draw("particles.additive",()->gpu.drawIndirect(0));
            else if (mode == 1)
                com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages.draw("particles.sprites",()->gpu.drawIndirect(1));
            else
                com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages.draw("particles.alpha",()->gpu.drawIndirect(5));

            RenderSystem.depthMask(true);
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableBlend();
            com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(0);
            GL30.glBindVertexArray(0);
        }

        private int mainPermutation() {
            return gpu.displayPermutation()!=0?gpu.displayPermutation():frame.sorted() ? frame.permutation() : gpu.sortBuffer(0);
        }

        // ------------------------------------------------------------------
        // Private helpers
        // ------------------------------------------------------------------

    
    /**
     * Set by the pack entity merge hook when it drew the MODEL segments this
     * frame (it fires mid-renderLevel, between the AFTER_SKY compute phase and
     * the AFTER_LEVEL draw phase); {@code endFrame} skips its own drawModels
     * accordingly (render arbitration) and clears the latch afterwards.
     * Written only from the render thread.
     */
    private boolean hookModelsDrawn = false;
    // Observable status for /cmi particle shaderpack status -- written by the merge
    // hook, read by the command, both on the render thread.
    public volatile String shaderPackPathStatus = "self-drawn";
    public volatile String shaderPackDepthStatus = "n/a";
    /** S-track state for /cmi particle shaderpack status: n/a / active / no shadow track / ... */
    public volatile String shaderPackShadowStatus = "n/a";
    /**
     * Diagnostics for /cmi particle shaderpack status: how many frames old the sort
     * permutation a pack hook last consumed was. 0 = the merged programs drew
     * THIS frame's cull/sort result; >= 1 = stale generation. MODEL shadows
     * use an independent current-generation list, reported separately.
     */
    public volatile String shaderPackPermStatus = "n/a";
    public volatile String shaderPackErrorStatus = "";

    /** Called by the pack entity merge hook after it drew the MODEL segments itself. */
    public void markHookModelDrawn() {
        this.hookModelsDrawn = true;
    }
    public static final ParticleRenderer INSTANCE=new ParticleRenderer();
    private final ParticleBuffers gpu=ParticleBuffers.INSTANCE;
    private final ParticlePrograms programs=ParticlePrograms.INSTANCE;
    private final ParticleAtlas allayAtlas=ParticleAtlas.ALLAY,spriteAtlas=ParticleAtlas.SPRITE;
    private final SharedFateGpu sharedFate=SharedFateGpu.INSTANCE;
    private ParticleRenderFrame frame;
    private ParticleRenderer() {}
    public void beginFrame() { hookModelsDrawn=false; }
    public int lastFinalPermAgeFrames() {
        return com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.publication()==null?-1:0;
    }

}
