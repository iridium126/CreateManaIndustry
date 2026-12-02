package com.iridium126.createmanaindustry.client.particles.engine;

import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ObjIntConsumer;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.xessfg.XessFgGpuMotion;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.ARBParallelShaderCompile;

import com.iridium126.createmanaindustry.CreateManaIndustry;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.opengl.GL20;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/**
 * Self-hosted GLSL programs for the particle engine, compiled with raw LWJGL
 * from the mod's bundled sources ({@code assets/createmanaindustry/shaders/
 * particles/*}). This deliberately bypasses Veil's {@code ShaderManager}, whose
 * compute programs turned out inert in this environment (dispatch with no GL
 * error and no kernel execution). Because we compile the GLSL ourselves, the
 * {@code layout(binding=N)} qualifiers are honored directly by GL, and the
 * programs work with or without Veil loaded.
 * <p>
 * Pipeline: reset -> update -> emit (fast path) or
 * reset -> update -> emit -> keygen -> radix{hist,scan,scatter} x1 (sorted
 * path: single-pass counting sort over an inverted 8-bit depth band, i.e.
 * back-to-front), then the model / textured-sprite / additive render programs.
 * <p>
 * A common {@link #PRELUDE} of {@code #define} constants is injected ahead of
 * every shader source; it is GENERATED from the {@code ParticleBuffers}
 * constants so the Java side stays the single source of truth for bindings,
 * indirect-buffer layout indices and structural sizes.
 * <p>
 * A {@code #version} header is prepended (raw GL requires one; Veil used to
 * inject it). Programs are rebuilt by {@link #rebuild()} — called lazily on the
 * render thread whenever {@link #needsRebuild()} is true, which the resource
 * reload listener flips. Changed sources compile incrementally; unchanged
 * sources reuse the active set, including across world transitions.
 */
public final class ParticlePrograms {
    public static final ParticlePrograms INSTANCE=new ParticlePrograms();
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(ParticlePrograms.class);

    private static final String GLSL_DIR = "shaders/particles/";
    private static final String VERSION = "#version 450 core\n";
    private record Specification(String vertex,String fragment,ObjIntConsumer<ParticlePrograms> install) {
        String path(){return GLSL_DIR+vertex;}
        String key(){return fragment==null?path():path()+"|"+GLSL_DIR+fragment;}
    }
    private static final List<Specification> SPECIFICATIONS=List.of(
        new Specification("prepare_dispatch.comp",null,(owner,id)->owner.prepareDispatch=id),
        new Specification("reset.comp",null,(owner,id)->owner.reset=id),
        new Specification("update_ordinary.comp",null,(owner,id)->owner.ordinaryUpdate=id),
        new Specification("update_model.comp",null,(owner,id)->owner.modelUpdate=id),
        new Specification("update_storm_gl.comp",null,(owner,id)->owner.update=id),
        new Specification("allay_animate.comp",null,(owner,id)->owner.allayAnimate=id),
        new Specification("model_prepare.comp",null,(owner,id)->owner.modelPrepare=id),
        new Specification("model_filter.comp",null,(owner,id)->owner.modelFilter=id),
        new Specification("model_compact.comp",null,(owner,id)->owner.modelCompact=id),
        new Specification("emit.comp",null,(owner,id)->owner.emit=id),
        new Specification("block_emit.comp",null,(owner,id)->owner.blockEmit=id),
        new Specification("keygen_ordinary.comp",null,(owner,id)->owner.ordinaryKeygen=id),
        new Specification("keygen_model.comp",null,(owner,id)->owner.keygen=id),
        new Specification("census_ordinary.comp",null,(owner,id)->owner.ordinaryCensus=id),
        new Specification("feather_tools.comp",null,(owner,id)->owner.featherTools=id),
        new Specification("gold_surface.comp",null,(owner,id)->owner.goldSurface=id),
        new Specification("feather_emit.comp",null,(owner,id)->owner.featherEmit=id),
        new Specification("feather.vsh","textured.fsh",(owner,id)->owner.featherRender=id),
        new Specification("storm_lod.comp",null,(owner,id)->owner.lodCompute=id),
        new Specification("storm_lod.vsh","model.fsh",(owner,id)->owner.lodRender=id),
        new Specification("storm_lod.vsh","textured.fsh",(owner,id)->owner.lodPixel=id),
        new Specification("storm_lod_composite.vsh","storm_lod_composite.fsh",(owner,id)->owner.lodComposite=id),
        new Specification("radix_hist.comp",null,(owner,id)->owner.radixHist=id),
        new Specification("radix_scan.comp",null,(owner,id)->owner.radixScan=id),
        new Specification("radix_scatter.comp",null,(owner,id)->owner.radixScatter=id),
        new Specification("capture.comp",null,(owner,id)->owner.capture=id),
        new Specification("gridbuild.comp",null,(owner,id)->owner.grid=id),
        new Specification("dome_contacts.comp",null,(owner,id)->owner.domeContacts=id),
        new Specification("dome_contact_control.comp",null,(owner,id)->owner.domeControl=id),
        new Specification("dome_contact_apply.comp",null,(owner,id)->owner.domeApply=id),
        new Specification("dome_contact_audit.comp",null,(owner,id)->owner.domeAudit=id),
        new Specification("dome_path.comp",null,(owner,id)->owner.domePath=id),
        new Specification("storm_depenetration_prepare.comp",null,(owner,id)->owner.depenetrationPrepare=id),
        new Specification("storm_depenetration_schedule.comp",null,(owner,id)->owner.depenetrationSchedule=id),
        new Specification("storm_depenetration.comp",null,(owner,id)->owner.depenetration=id),
        new Specification("hit.comp",null,(owner,id)->owner.hit=id),
        new Specification("damage_prepare.comp",null,(owner,id)->owner.damagePrepare=id),
        new Specification("stormpos.comp",null,(owner,id)->owner.stormPos=id),
        new Specification("column_snapshot.comp",null,(owner,id)->owner.columnSnapshot=id),
        new Specification("column_restore.comp",null,(owner,id)->owner.columnRecovery=id),
        new Specification("wavecontact.comp",null,(owner,id)->owner.waveContact=id),
        new Specification("additive.vsh","additive.fsh",(owner,id)->owner.render=id),
        new Specification("textured.vsh","textured.fsh",(owner,id)->owner.texturedRender=id),
        new Specification("model.vsh","model.fsh",(owner,id)->owner.modelRender=id));

    private static final class Reload implements AutoCloseable {
        final Map<String,String> sources;
        final boolean motionCapture;
        final Map<String,Integer> completed=new HashMap<>();
        final long started=System.nanoTime();
        final boolean parallel=GL.getCapabilities().GL_ARB_parallel_shader_compile;
        final int previousThreads=parallel?GL11.glGetInteger(ARBParallelShaderCompile.GL_MAX_SHADER_COMPILER_THREADS_ARB):0;
        GpuShaderCompiler.Compilation current;
        UpdateResourceInterface.Report updateInterface;
        int index;
        long programStarted,progress;
        boolean closed;
        Reload(Map<String,String> sources, boolean motionCapture){
            this.sources=sources;
            this.motionCapture=motionCapture;
            if(parallel)ARBParallelShaderCompile.glMaxShaderCompilerThreadsARB(2);
            else LOGGER.warn(CMILog.PARTICLES + "background shader compilation unavailable; compiling one stage per frame synchronously");
        }
        boolean advance(){
            var specification=SPECIFICATIONS.get(index);
            if(current==null){
                programStarted=progress=System.nanoTime();
                LOGGER.info(CMILog.PARTICLES + "shader compilation {}/{} started: {} ({})",index+1,SPECIFICATIONS.size(),specification.path(),parallel?"background":"synchronous fallback");
                String vertex=VERSION+PRELUDE+sources.get(specification.path());
                if (specification.fragment == null) {
                    current = GpuShaderCompiler.beginCompute(specification.path(), vertex);
                } else {
                    String fragment = VERSION + PRELUDE + sources.get(GLSL_DIR + specification.fragment);
                    if (motionCapture) {
                        var decorated = com.iridium126.createmanaindustry.client.xessfg.XessFgGpuShaderSources.particle(
                                specification.path().substring(GLSL_DIR.length()), vertex, fragment);
                        if (decorated != null) {
                            vertex = decorated.vertex();
                            fragment = decorated.fragment();
                        }
                    }
                    current = GpuShaderCompiler.beginGraphics(specification.path(), vertex, fragment);
                }
                return false;
            }
            if(!current.poll()){
                long now=System.nanoTime();if(now-progress>=5_000_000_000L){progress=now;LOGGER.info(CMILog.PARTICLES + "shader compilation still pending: {} ({}s); retaining active programs",specification.path(),(now-programStarted)/1_000_000_000L);}return false;
            }
            int linked=current.take();current.close();current=null;
            try{com.iridium126.createmanaindustry.client.gpu.shader.GpuProgramContract.installSamplers(linked);
                com.iridium126.createmanaindustry.client.gpu.shader.GpuProgramContract.verify(linked,specification.path());
                if(specification.vertex.startsWith("update_"))SimulationParameters.verify(linked);
                if(specification.vertex.equals("update_storm_gl.comp"))updateInterface=UpdateResourceInterface.verify(linked,16);}
            catch(RuntimeException invalid){com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(linked);throw invalid;}
            completed.put(specification.key(),linked);index++;
            LOGGER.info(CMILog.PARTICLES + "shader compilation finished: {} ({}ms)",specification.path(),(System.nanoTime()-programStarted)/1_000_000L);
            return index==SPECIFICATIONS.size();
        }
        int take(String key){Integer id=completed.remove(key);return id==null?0:id;}
        @Override public void close(){
            if(closed)return;closed=true;
            if(current!=null){current.close();current=null;}
            for(int program:completed.values())com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(program);completed.clear();
            if(parallel&&GL11.glGetInteger(ARBParallelShaderCompile.GL_MAX_SHADER_COMPILER_THREADS_ARB)==2)ARBParallelShaderCompile.glMaxShaderCompilerThreadsARB(previousThreads);
        }
    }

    /**
     * Common GLSL header injected ahead of every shader source: engine-wide
     * constants generated from the {@code ParticleBuffers} constants so there
     * is exactly one place to change a binding or an indirect-layout index.
     * Plain {@code #define}s rather than {@code const}s because they must stay
     * legal inside {@code layout()} qualifiers on every driver (macro
     * substitution is textual and needs no constant-expression support).
     */
    private static final String PRELUDE = buildPrelude();

    public static String commonPrelude(){return PRELUDE;}

    private static String buildPrelude() {
        StringBuilder sb = new StringBuilder(com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.glsl());
        sb.append(ParticleAtlasLayout.shaderPrelude());
        sb.append("#define CMI_MANA_BEAM_TYPE ")
                .append(com.iridium126.createmanaindustry.client.particles.emitter.ManaBeamEmission.TYPE).append("u\n");
        sb.append("#define CMI_GOLD_TYPE ").append(com.iridium126.createmanaindustry.client.particles.emitter.AllayGoldSpecs.TYPE).append("u\n#define CMI_GOLD_MAX ").append(com.iridium126.createmanaindustry.client.particles.emitter.AllayGoldSpecs.MAX_COUNT).append("u\n");
        // A uniform zero origin prevents pathological cold linking of large constant
        // SSBO ranges on tested NVIDIA drivers. Apply it once at every access, so
        // relative addresses remain visible to alias analysis in the update kernel.
        sb.append("#ifndef CMI_STORM_STATE_BASE_DECLARED\n#define CMI_STORM_STATE_BASE_DECLARED\nuniform uint uStormStateBase;\n#define CMI_STATE(pool,index) pool.words[uStormStateBase+(index)]\n#endif\n");
        sb.append("#define CMI_DOME_JOIN_DELTA_Y ").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DOME_JOIN_DELTA_Y).append("u\n");
        sb.append(com.iridium126.createmanaindustry.client.allaystorm.ColumnGpuLayout.glsl());
        sb.append("#define CMI_NAV_EXTRA_BASE (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.NAV_EXTRA).append("u)\n");
        sb.append("#define CMI_DEPEN_STREAK_BASE (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.GATHER_STREAK).append("u)\n");
        sb.append("#define CMI_DEPEN_READY_BASE (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.GATHER_READY).append("u)\n");
        sb.append("#define CMI_DEPEN_MASK (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DEPEN_MASK).append("u)\n");
        sb.append("#define CMI_DEPEN_CONTROL (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DEPEN_CONTROL).append("u)\n");
        sb.append("#define CMI_DEPEN_JOBS (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DEPEN_JOBS).append("u)\n");
        sb.append("#define CMI_DOME_CONTACT_DELTA (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DOME_CONTACT_DELTA).append("u)\n");
        sb.append("#define CMI_DOME_CONTACT_QUEUE (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DOME_CONTACT_QUEUE).append("u)\n");
        sb.append("#define CMI_DOME_CONTACT_ARGS (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DOME_CONTACT_ARGS).append("u)\n");
        sb.append("#define CMI_DOME_HANDOFF_SECONDS ").append(com.iridium126.createmanaindustry.content.allaystorm.DomeTemplate.HANDOFF_SECONDS).append("\n");
        sb.append("#define CMI_DOME_POSE (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.DOME_POSE).append("u)\n");
        sb.append("#define CMI_GEODE_STAGE_BASE (").append(com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.GEODE_STAGE).append("u)\n");
        sb.append("// ==== CMI particle engine common constants ====\n");
        sb.append(com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes.interpolationShader());
        sb.append("// ==== GENERATED from ParticleBuffers by ParticlePrograms -- edit THERE, not here ====\n");
        sb.append("#define BIND_IDENTITY ").append(ParticleBuffers.IDENTITY_BB).append('\n');
        sb.append("#define BIND_POPULATION_READ ").append(ParticleBuffers.POPULATION_READ_BB).append('\n');
        sb.append("#define BIND_POPULATION_WRITE ").append(ParticleBuffers.POPULATION_WRITE_BB).append('\n');
        sb.append("#define BIND_WAVE_STAMP ").append(ParticleBuffers.WAVE_STAMP_BB).append('\n');
        sb.append("#define BIND_DISPATCH ").append(ParticleBuffers.DISPATCH_BB).append('\n');
        sb.append("#define BIND_POOL_READ ").append(ParticleBuffers.PARTICLE_BB_READ).append('\n');
        sb.append("#define BIND_POOL_WRITE ").append(ParticleBuffers.PARTICLE_BB_WRITE).append('\n');
        sb.append("#define BIND_INDIRECT ").append(ParticleBuffers.INDIRECT_BB).append('\n');
        sb.append("#define BIND_COUNTER ").append(ParticleBuffers.COUNTER_BB).append('\n');
        sb.append("#define BIND_EMITCMD ").append(ParticleBuffers.EMIT_BB).append('\n');
        sb.append("#define BIND_EMITTER ").append(ParticleBuffers.EMITTER_BB).append('\n');
        sb.append("#define BIND_SORT_READ ").append(ParticleBuffers.SORTREAD_BINDING).append('\n');
        sb.append("#define BIND_SORT_WRITE ").append(ParticleBuffers.SORTWRITE_BINDING).append('\n');
        sb.append("#define BIND_ORDER_ADD ").append(ParticleBuffers.ORDERADD_BINDING).append('\n');
        sb.append("#define BIND_HIST ").append(ParticleBuffers.HIST_BINDING).append('\n');
        sb.append("#define BIND_OFFSETS ").append(ParticleBuffers.OFFSET_BINDING).append('\n');
        sb.append("#define BIND_BAKEMETA ").append(ParticleBuffers.BAKEMETA_BINDING).append('\n');
        sb.append("#define BIND_MODELGEO ").append(ParticleBuffers.MODELGEO_BINDING).append('\n');
        sb.append("#define BIND_PREV_COUNTER ").append(ParticleBuffers.PREVCOUNTER_BINDING).append('\n');
        sb.append("#define BIND_ORDER_OPAQUE ").append(ParticleBuffers.ORDEROPAQUE_BINDING).append('\n');
        sb.append("#define BIND_GRID ").append(ParticleBuffers.GRID_BB).append('\n');
        // NO 'u' suffix: used as a GLSL ARRAY DIMENSION, which wants a signed
        // integer constant; mixed int/uint arithmetic at the use sites promotes
        // correctly.
        sb.append("#define GRID_TABLE ").append(ParticleBuffers.GRID_TABLE).append('\n');
        sb.append("#define INDIRECT_COMMANDS ").append(ParticleBuffers.INDIRECT_COMMANDS).append('\n');
        sb.append("#define INDIRECT_STRIDE ").append(ParticleBuffers.INDIRECT_STRIDE).append('\n');
        sb.append("#define INDIRECT_UINTS ").append(ParticleBuffers.INDIRECT_UINTS).append('\n');
        sb.append("#define IDX_CNT_ADD ").append(ParticleBuffers.IDX_CNT_ADD).append('\n');
        sb.append("#define IDX_CNT_SPRITE ").append(ParticleBuffers.IDX_CNT_SPRITE).append('\n');
        sb.append("#define IDX_CNT_MODELOP ").append(ParticleBuffers.IDX_CNT_MODELOP).append('\n');
        sb.append("#define IDX_CNT_CARRIER ").append(ParticleBuffers.IDX_CNT_CARRIER).append('\n');
        sb.append("#define IDX_CNT_GHOST ").append(ParticleBuffers.IDX_CNT_GHOST).append('\n');
        sb.append("#define IDX_CNT_ALPHA ").append(ParticleBuffers.IDX_CNT_ALPHA).append('\n');
        var featherConstants=java.util.Map.of("TYPE",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.TYPE,
                "MAX",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.MAX_FEATHERS,
                "GROUND",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.GROUND,
                "VISIBLE",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.VISIBLE,
                "IMPULSES",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.IMPULSES,
                "MAX_BLASTS_PER_STEP",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.MAX_BLASTS_PER_STEP,
                "REQUEST_HASH",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.REQUEST_HASH,
                "REQUESTS",com.iridium126.createmanaindustry.client.particles.emitter.AllayFeatherLayout.REQUESTS);
        featherConstants.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry->sb.append("#define CMI_FEATHER_").append(entry.getKey()).append(' ').append(entry.getValue()).append("u\n"));
        sb.append("#define VEC4_PER_PARTICLE ").append(ParticleBuffers.VEC4_PER_PARTICLE).append("u\n");
        sb.append("#define VEC4_PER_EMITTER ").append(ParticleBuffers.VEC4_PER_EMITTER).append("u\n");
        sb.append("#define SORT_GROUP_THRESHOLD ").append(ParticleBuffers.SORT_GROUP_THRESHOLD).append("u\n");
        sb.append("#define RADIX_BINS ").append(ParticleBuffers.RADIX_BINS).append("u\n");
        sb.append("#define DEPTH_BANDS ").append(ParticleBuffers.DEPTH_BANDS).append("u\n");
        sb.append("#define BAND_NEAR ").append(ParticleBuffers.BAND_NEAR).append('\n');
        // bit position of the material bits inside the 10-bit sort key (8 = low byte is the depth band)
        sb.append("#define SORT_KEY_TYPE_SHIFT ").append(ParticleBuffers.SORT_TYPE_SHIFT).append("u\n");
        sb.append("#define MODEL_VERTEX_FLOATS ").append(AllayModelGeometry.VERTEX_FLOATS).append('\n');
        // HP / melee-hit system
        sb.append("#define BIND_DAMAGE ").append(ParticleBuffers.DAMAGE_BB).append('\n');
        sb.append("#define BIND_HIT ").append(ParticleBuffers.HIT_BB).append('\n');
        sb.append("#define DAMAGE_QUEUE_CAP ").append(ParticleBuffers.DAMAGE_QUEUE_CAP).append("u\n");
        // storm sync: all-player repulsion, correction slots, authority readback
        sb.append("#define BIND_PLAYERS ").append(ParticleBuffers.PLAYERS_BB).append('\n');
        sb.append("#define BIND_CORRECTION ").append(ParticleBuffers.CORRECTION_BB).append('\n');
        sb.append("#define BIND_STORMPOS ").append(ParticleBuffers.STORMPOS_BB).append('\n');
        // dive-wave contact self-report staging
        sb.append("#define BIND_WAVECONTACT ").append(ParticleBuffers.WAVECONTACT_BB).append('\n');
        sb.append("#define WAVECONTACT_CAP ").append(ParticleBuffers.WAVECONTACT_CAP).append("u\n");
        // storm identity packing: bits 0..17 memberIdx+1, bit 18 the wave latch
        sb.append("#define MEMBER_IDX_MASK ").append(ParticleBuffers.MEMBER_IDX_MASK).append("u\n");
        sb.append("#define MEMBER_LATCH_BIT ").append(ParticleBuffers.MEMBER_LATCH_BIT).append("u\n");
        // storm identity -> pool-slot map (combat origin resolution)
        sb.append("#define BIND_MEMBERMAP ").append(ParticleBuffers.MEMBERMAP_BB).append('\n');
        // keygen's carrier-sink dual-write target (second sort buffer)
        sb.append("#define BIND_CARRIERSINK ").append(ParticleBuffers.CARRIERSINK_BB).append('\n');
        sb.append("#define MAX_STORM_PLAYERS ").append(ParticleBuffers.MAX_STORM_PLAYERS).append("u\n");
        sb.append("#define STORMPOS_CAP ").append(ParticleBuffers.STORMPOS_CAP).append("u\n");
        // held-item carrier region capacity (keygen's overflow guard)
        sb.append("#define CARRIER_CAP ").append(ParticleBuffers.CARRIER_CAP).append("u\n");
        // vanilla pick forgiveness (unscaled AABB inflation, like GameRenderer)
        sb.append("#define HIT_INFLATE ").append(ParticleBuffers.HIT_INFLATE).append('\n');
        // rest-pose model above-feet height in blocks (vanilla size divisor)
        sb.append("#define MODEL_ABOVE_FEET ").append(AllayModelGeometry.MODEL_ABOVE_FEET).append('\n');
        // held item (MODEL partId 7): the vanilla handheld display transform as
        // ONE constant mat4 — JOML-computed from the frozen vanilla constants,
        // see HeldItemGeometry (the pack merged source declares it as a const
        // instead — #defines do not survive the AST transplant)
        sb.append("#define CMI_HELD_DISPLAY ").append(HeldItemGeometry.displayMatrixGLSL()).append('\n');
        sb.append("#define DAMAGE_ENTRY_WORDS ").append(ParticleBuffers.DAMAGE_ENTRY_BYTES / 4).append("u\n");
        for (var material : com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes.Material.values())
            sb.append("#define CMI_MATERIAL_").append(material.name()).append(' ').append(material.index()).append("u\n");
        return sb.toString();
    }

    private int prepareDispatch;
    public int prepareDispatch() { return prepareDispatch; }
    private int reset;
    private int update;
    private int ordinaryUpdate,modelUpdate;
    public int ordinaryUpdate(){return ordinaryUpdate;}
    public int modelUpdate(){return modelUpdate;}
    private int allayAnimate,modelPrepare,modelFilter,modelCompact;
    public int modelFilter(){return modelFilter;}
    public int modelCompact(){return modelCompact;}
    public int modelPrepare(){return modelPrepare;}
    public int allayAnimate(){return allayAnimate;}
    private int emit;
    private int blockEmit;
    private int lodCompute,lodRender,lodComposite,lodPixel;
    public int lodPixel(){return lodPixel;}
    public int lodCompute(){return lodCompute;}
    public int lodRender(){return lodRender;}
    public int lodComposite(){return lodComposite;}
    private int keygen;
    private int ordinaryKeygen,ordinaryCensus;
    private int radixHist;
    private int radixScan;
    private int radixScatter;
    private int capture;
    private int grid;           // boids spatial-hash build (storm swarms)
    private int domeContacts,domeControl,domeApply,domeAudit;
    public int domeContacts(){return domeContacts;}
    private int depenetrationPrepare,depenetrationSchedule,depenetration;
    public int depenetrationPrepare(){return depenetrationPrepare;}
    public int depenetrationSchedule(){return depenetrationSchedule;}
    public int depenetration(){return depenetration;}
    private int domePath;
    public int domePath(){return domePath;}
    private int hit;            // per-frame crosshair hit query (melee targeting)
    private int damagePrepare;
    public int damagePrepare(){return damagePrepare;}
    private int columnRecovery;
    public int columnRecovery() { return columnRecovery; }
    private int columnSnapshot;
    public int columnSnapshot() { return columnSnapshot; }
    private int stormPos;       // authority readback: near-player members (storm sync)
    private int waveContact;    // dive-wave contact self-report detection (storm waves)
    private int render;          // additive billboards (soft circle)
    private int texturedRender;  // textured sprite billboards: uMode 0 blended / 1 OPAQUE cutout
    private int featherTools,featherEmit,featherRender,goldSurface;
    public int goldSurface(){return goldSurface;}
    public int featherTools(){return featherTools;}
    public int featherEmit(){return featherEmit;}
    public int featherRender(){return featherRender;}
    private int modelRender;     // instanced allay models via one merged multi-draw

    private volatile boolean dirty = true;
    private Map<String,String> committedSources=Map.of();
    private String committedDigest;
    /** Captures use published include-expanded source, never a pending resource reload. */
    public String committedPlain(String file){String value=committedSources.get(GLSL_DIR+file);if(value==null)throw new IllegalStateException("Particle source is not published: "+file);return value;}
    public String diagnosticProgramName(int id){
        if(id==update)return "update_storm_gl.comp";if(id==ordinaryUpdate)return "update_ordinary.comp";if(id==modelUpdate)return "update_model.comp";if(id==grid)return "gridbuild.comp";if(id==prepareDispatch)return "prepare_dispatch.comp";if(id==reset)return "reset.comp";
        if(id==domeContacts)return "dome_contacts.comp";if(id==domeControl)return "dome_contact_control.comp";if(id==domeApply)return "dome_contact_apply.comp";if(id==domeAudit)return "dome_contact_audit.comp";if(id==domePath)return "dome_path.comp";
        if(id==depenetrationPrepare)return "storm_depenetration_prepare.comp";if(id==depenetrationSchedule)return "storm_depenetration_schedule.comp";if(id==depenetration)return "storm_depenetration.comp";if(id==columnRecovery)return "column_restore.comp";if(id==waveContact)return "wavecontact.comp";
        return "external-program-binary";
    }
    /** Hash the actual published, include-expanded sources, rather than files awaiting reload. */
    public String diagnosticSourceDigest(){
        if(committedSources.isEmpty())return "unavailable";
        if(committedDigest!=null)return committedDigest;
        try{var digest=java.security.MessageDigest.getInstance("SHA-256");digest.update((VERSION+PRELUDE).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            digest.update((byte)(committedMotionCapture?1:0));
            for(var entry:new java.util.TreeMap<>(committedSources).entrySet()){digest.update(entry.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));digest.update((byte)0);digest.update(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));digest.update((byte)0);}
            return committedDigest=java.util.HexFormat.of().formatHex(digest.digest());
        }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
    private Reload pendingReload;
    private boolean committedMotionCapture, requestedMotionCapture;

    /** Marks the programs stale; {@link #rebuild()} is safe to call any time. */
    public void requestRebuild() {
        ParticleChainCapture.INSTANCE.invalidate("resource reload requested");
        ClientFrameCapture.INSTANCE.invalidate("resource reload requested");
        ParticleChainCapture.INSTANCE.invalidate("resource reload requested");
        this.dirty = true;
    }

    public boolean needsRebuild() {
        boolean target = XessFgGpuMotion.shaderSupport();
        if (target != requestedMotionCapture) {
            requestedMotionCapture = target;
            dirty = true;
        }
        return this.dirty||this.pendingReload!=null;
    }

    public boolean motionCaptureReady() {
        return ready() && committedMotionCapture;
    }

    /** Advances the pending compilation; returns true only on atomic publication. Render-thread only. */
    public boolean rebuild() {
        return rebuildWithSources(ParticlePrograms::load);
    }

    boolean rebuildWithSources(Function<String,String> loader){
        try {
            if(dirty){
                dirty=false;var sources=new LinkedHashMap<String,String>();
                for(var specification:SPECIFICATIONS){sources.computeIfAbsent(specification.path(),loader);if(specification.fragment!=null)sources.computeIfAbsent(GLSL_DIR+specification.fragment,loader);}
                for(var specification:SPECIFICATIONS)if(!sources.containsKey(specification.path())||specification.fragment!=null&&!sources.containsKey(GLSL_DIR+specification.fragment))throw new IllegalStateException("Missing particle shader: "+specification.path());
                boolean motionCapture = XessFgGpuMotion.shaderSupport();
                requestedMotionCapture = motionCapture;
                if(pendingReload==null||pendingReload.motionCapture!=motionCapture||!pendingReload.sources.equals(sources)){
                    if(pendingReload!=null){pendingReload.close();pendingReload=null;}
                    if(ready()&&committedMotionCapture==motionCapture&&committedSources.equals(sources)){LOGGER.info(CMILog.PARTICLES + "shader sources unchanged; reusing active programs");return false;}
                    pendingReload=new Reload(Map.copyOf(sources), motionCapture);
                }
            }
            if(pendingReload==null||!pendingReload.advance())return false;
            Reload finished=pendingReload;pendingReload=null;
            try {
                boolean published=rebuildWithCompiler(finished::take,(vertex,fragment)->finished.take(vertex+"|"+fragment));
                if(published){updateInterface=finished.updateInterface;committedSources=finished.sources;committedMotionCapture=finished.motionCapture;committedDigest=null;LOGGER.info(CMILog.PARTICLES + "shader set published atomically ({}ms)",(System.nanoTime()-finished.started)/1_000_000L);}
                return published;
            } finally {finished.close();}
        } catch(RuntimeException failure){
            if(pendingReload!=null){pendingReload.close();pendingReload=null;}
            LOGGER.error(CMILog.PARTICLES + "shader reload failed; retaining previous program set",failure);return false;
        }
    }

    /** Package-private injection seam for real-driver reload failure tests. */
    boolean rebuildWithCompiler(java.util.function.ToIntFunction<String> compute,
                             java.util.function.BiFunction<String, String, Integer> graphics) {
        this.dirty = false;
        ParticlePrograms candidate = new ParticlePrograms();
        try {
            for(var specification:SPECIFICATIONS)specification.install.accept(candidate,specification.fragment==null?compute.applyAsInt(specification.path()):graphics.apply(specification.path(),GLSL_DIR+specification.fragment));
            if (!candidate.ready()) {
                LOGGER.error(CMILog.PARTICLES + "shader reload failed; retaining previous program set");
                return false;
            }
            this.delete();
            this.prepareDispatch = candidate.prepareDispatch; candidate.prepareDispatch = 0;
            this.reset = candidate.reset; candidate.reset = 0;
            this.update = candidate.update; candidate.update = 0;
            this.ordinaryUpdate=candidate.ordinaryUpdate;candidate.ordinaryUpdate=0;
            this.modelUpdate=candidate.modelUpdate;candidate.modelUpdate=0;
            this.modelFilter=candidate.modelFilter;candidate.modelFilter=0;this.modelCompact=candidate.modelCompact;candidate.modelCompact=0;this.modelPrepare=candidate.modelPrepare;candidate.modelPrepare=0;this.allayAnimate=candidate.allayAnimate;candidate.allayAnimate=0;
            this.emit = candidate.emit; candidate.emit = 0;
            this.blockEmit = candidate.blockEmit; candidate.blockEmit = 0;
            this.keygen = candidate.keygen; candidate.keygen = 0;
            this.ordinaryKeygen=candidate.ordinaryKeygen;candidate.ordinaryKeygen=0;
            this.ordinaryCensus=candidate.ordinaryCensus;candidate.ordinaryCensus=0;
            this.goldSurface=candidate.goldSurface;candidate.goldSurface=0;this.featherTools=candidate.featherTools;candidate.featherTools=0;this.featherEmit=candidate.featherEmit;candidate.featherEmit=0;this.featherRender=candidate.featherRender;candidate.featherRender=0;
            this.lodCompute=candidate.lodCompute;candidate.lodCompute=0;this.lodRender=candidate.lodRender;candidate.lodRender=0;this.lodComposite=candidate.lodComposite;candidate.lodComposite=0;this.lodPixel=candidate.lodPixel;candidate.lodPixel=0;
            this.radixHist = candidate.radixHist; candidate.radixHist = 0;
            this.radixScan = candidate.radixScan; candidate.radixScan = 0;
            this.radixScatter = candidate.radixScatter; candidate.radixScatter = 0;
            this.capture = candidate.capture; candidate.capture = 0;
            this.grid = candidate.grid; candidate.grid = 0;
            this.domeContacts = candidate.domeContacts; candidate.domeContacts = 0;
            this.domeControl=candidate.domeControl;candidate.domeControl=0;this.domeApply=candidate.domeApply;candidate.domeApply=0;this.domeAudit=candidate.domeAudit;candidate.domeAudit=0;
            DomeBodyContacts.register(new DomeBodyContacts.Programs(domeControl,domeContacts,domeApply,domeAudit));
            this.depenetrationPrepare=candidate.depenetrationPrepare;candidate.depenetrationPrepare=0;this.depenetration=candidate.depenetration;candidate.depenetration=0;this.depenetrationSchedule=candidate.depenetrationSchedule;candidate.depenetrationSchedule=0;
            this.domePath = candidate.domePath; candidate.domePath = 0;
            this.hit = candidate.hit; candidate.hit = 0;
            this.damagePrepare=candidate.damagePrepare;candidate.damagePrepare=0;
            this.stormPos = candidate.stormPos; candidate.stormPos = 0;
            this.columnSnapshot = candidate.columnSnapshot; candidate.columnSnapshot = 0;
            this.columnRecovery = candidate.columnRecovery; candidate.columnRecovery = 0;
            this.waveContact = candidate.waveContact; candidate.waveContact = 0;
            this.render = candidate.render; candidate.render = 0;
            this.texturedRender = candidate.texturedRender; candidate.texturedRender = 0;
            this.modelRender = candidate.modelRender; candidate.modelRender = 0;
            return true;
        } finally {
            candidate.delete();
        }
    }

    public void configureStatic(int capacity) {
        for (int p : new int[] {prepareDispatch, update, ordinaryUpdate,modelUpdate,columnRecovery, emit, blockEmit}) {
            int location = GL20.glGetUniformLocation(p, "uCapacity");
            if (location >= 0) com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.uniform1ui(p, location, capacity);
        }
    }

    public boolean ready() {
        return ordinaryUpdate!=0&&modelUpdate!=0&&goldSurface!=0&&featherTools!=0&&featherEmit!=0&&featherRender!=0&&lodPixel!=0&&lodCompute!=0&&lodRender!=0&&lodComposite!=0&&this.modelFilter!=0&&this.modelCompact!=0&&this.allayAnimate!=0&&this.modelPrepare!=0&&this.prepareDispatch != 0 && this.blockEmit != 0 && this.reset != 0 && this.update != 0 && this.emit != 0 && this.render != 0
                && this.texturedRender != 0 && this.modelRender != 0
                && this.keygen != 0 && this.ordinaryKeygen!=0&&this.ordinaryCensus!=0 && this.radixHist != 0 && this.radixScan != 0
                && this.radixScatter != 0 && this.capture != 0 && this.grid != 0
                && this.hit != 0 && this.damagePrepare!=0 && this.stormPos != 0 && this.columnSnapshot != 0 && this.columnRecovery != 0 && this.waveContact != 0 && this.domeContacts!=0 && this.domeControl!=0 && this.domeApply!=0 && this.domeAudit!=0 && this.domePath!=0 && this.depenetration!=0 && this.depenetrationSchedule!=0 && this.depenetrationPrepare!=0;
    }

    public int reset() {
        return this.reset;
    }

    public int update() {
        return this.update;
    }
    private UpdateResourceInterface.Report updateInterface;
    public String updateInterface(){return updateInterface==null?"not linked/verified":updateInterface.toString();}

    public int blockEmit() { return this.blockEmit; }

    public int emit() {
        return this.emit;
    }

    public int keygen() {
        return this.keygen;
    }
    public int ordinaryKeygen(){return ordinaryKeygen;}
    public int ordinaryCensus(){return ordinaryCensus;}

    public int radixHist() {
        return this.radixHist;
    }

    public int radixScan() {
        return this.radixScan;
    }

    public int radixScatter() {
        return this.radixScatter;
    }

    public int capture() {
        return this.capture;
    }

    public int grid() {
        return this.grid;
    }

    public int hit() {
        return this.hit;
    }

    public int stormPos() {
        return this.stormPos;
    }

    public int waveContact() {
        return this.waveContact;
    }

    public int render() {
        return this.render;
    }

    public int texturedRender() {
        return this.texturedRender;
    }

    public int modelRender() {
        return this.modelRender;
    }

    // ------------------------------------------------------------------
    // GL helpers
    // ------------------------------------------------------------------

    /**
     * Public plain-source loader (include-resolved, no PRELUDE/#version) for
     * consumers outside this package -- the shader-pack compiler assembles the
     * merged MODEL vertex source from the same chunk files this class compiles.
     */
    public static String loadPlain(String path) {
        String s = load(path);
        return s == null ? "" : s;
    }

    /** Include-resolved source named relative to shaders/particles/, without #version or PRELUDE. */
    public static String loadParticlePlain(String name) {
        String s = ParticleShaderSource.loadParticle(name, ParticlePrograms::readSource);
        return s == null ? "" : s;
    }

    /** Per-tier atlas UV rects ({@code uHeldItemUV}) for the MODEL render path. */

    /**
     * Loads a bundled shader file as text, or null on failure. Lines of the form
     * {@code #pragma cmi_include chunks/name.glsl} (path relative to
     * {@code shaders/particles/}) are replaced with the referenced file's content,
     * recursively up to a small depth bound. This is the shared-source mechanism
     * that keeps the pose math single-sourced between model.vsh and the
     * shader-pack merged programs (see ParticleVertexInjector).
     */
    private static String load(String path) {
        return ParticleShaderSource.loadResource(path, ParticlePrograms::readSource);
    }

    private static String readSource(String path) {
        ResourceManager rm = Minecraft.getInstance().getResourceManager();
        ResourceLocation id = CreateManaIndustry.modLoc(path);
        String raw;
        try (Reader r = rm.openAsReader(id)) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1)
                sb.append(buf, 0, n);
            raw = sb.toString();
        } catch (IOException e) {
            LOGGER.error(CMILog.PARTICLES + "cannot read shader {}", id, e);
            return null;
        }
        for (String phase : new String[] {"spawn", "update"})
            if (raw.contains("#pragma cmi_types " + phase)) raw = raw.replace("#pragma cmi_types " + phase,
                    com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes.shaderHooks(phase));
        return raw;
    }

    /** Deletes all program ids. Render-thread only. */
    public void delete() {
        updateInterface=null;
        DomeBodyContacts.unregister(domeContacts);
        if(pendingReload!=null){pendingReload.close();pendingReload=null;}
        committedSources=Map.of();
        committedDigest=null;
        for (int p : new int[] {
                this.modelFilter,this.modelCompact,this.modelPrepare,this.allayAnimate,this.prepareDispatch, this.reset, this.update,this.ordinaryUpdate,this.modelUpdate, this.emit, this.blockEmit, this.keygen,this.ordinaryKeygen,this.ordinaryCensus,
                this.radixHist, this.radixScan, this.radixScatter, this.capture,
                this.grid, this.hit, this.damagePrepare,this.stormPos,this.columnSnapshot,this.columnRecovery, this.waveContact,this.domeContacts,this.domeControl,this.domeApply,this.domeAudit,this.domePath,this.depenetration,this.depenetrationSchedule,this.depenetrationPrepare,
                this.goldSurface,this.featherTools,this.featherEmit,this.featherRender,this.render, this.texturedRender, this.modelRender, this.lodCompute,this.lodRender,this.lodComposite,this.lodPixel }) {
            if (p != 0){com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.clearUniformProgram(p);com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(p);}
        }
        this.modelFilter=this.modelCompact=this.modelPrepare=this.allayAnimate=0;
        this.prepareDispatch = this.reset = this.update = this.emit = this.blockEmit = this.keygen = 0;
        this.ordinaryUpdate=this.modelUpdate=0;
        this.ordinaryKeygen=this.ordinaryCensus=0;
        this.radixHist = this.radixScan = this.radixScatter = this.capture = 0;
        this.grid = this.hit = this.damagePrepare = this.stormPos = this.waveContact = 0;
        this.domeContacts=0;this.domeControl=0;this.domeApply=0;this.domeAudit=0;this.domePath=0;this.depenetration=0;this.depenetrationSchedule=0;this.depenetrationPrepare=0;this.columnSnapshot=0;this.columnRecovery=0;
        this.goldSurface=this.featherTools=this.featherEmit=this.featherRender=0;
        this.render = this.texturedRender = this.modelRender = 0;
        this.lodCompute=this.lodRender=this.lodComposite=this.lodPixel=0;
    }
}
