package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.xessfg.XessFgIrisOptions;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.ImageInformation;
import net.irisshaders.iris.shaderpack.option.ShaderPackOptions;
import net.irisshaders.iris.shaderpack.materialmap.*;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.nio.file.Path;
import java.util.*;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;

/** One loading/pipeline generation. All source IO is performed by begin(), never by draw callers. */
public final class ShaderPackSession {
    private static long sequence;
    private static boolean bypassNext,omitCloudsNext;
    private static String retryCause="";
    private static ShaderPackSession current=empty();
    private final long generation=++sequence;
    private final Path root;
    private final ShaderPackInventory inventory;
    private final ShaderPatchPlan patch;
    private final NativeRiftPatchPlan rift;
    private final StormCloudDensityPatchPlan clouds;
    private final PackCapabilities capabilities;
    private final XessFgPack xessFgPack;
    private final DlssPack dlssPack;
    private final boolean xessFgHandDeformation;
    private final boolean iterationRpRtx;
    private final boolean rtxInterop;
    private boolean rtxOwnsRaster, rrPublished, nrdPublished, nrdAvailable, sigmaPublished;
    private final Map<String, String> rrSources;
    private final Map<String, String> nrdSources;
    private final Map<String, String> dxrSources;
    private final Map<String, String> nativeFilterSources;
    private String nrdStatus = "awaiting eligible composite stages";
    private String sigmaStatus = "awaiting eligible opaque shadow receivers";
    private String rrStatus = "waiting for a compatible reconstruction frame";
    private boolean rrHistory;
    private int skippedNativeFilters;
    private boolean dxrFrame, rrFrame, sigmaFrame;
    private int nrdFrameSignals;
    private String rayError = "";
    private DxrResult rayResult;
    public enum DxrResult {
        SUBMITTED("compact DXR batch submitted for diffuse, specular, shadows and refraction"),
        NO_MESH("DXR selected; no resident opaque geometry");

        final String description;
        DxrResult(String description) { this.description = description; }
    }
    private boolean emptyReflectionPass;
    private boolean terrainMotion;
    private ShaderPackOptions options;
    private Object pipeline;
    private int width=-1,height=-1;
    private long revision, pipelineRevision;
    private boolean mapsApplied, retryUsed;
    private String failure="";
    private long nativeRevision=-1;
    private boolean nativeReady;
    private float nativeGamma=1;
    private String nativeReason="active programs not checked";
    private boolean riftReady;
    private int rtwWarp;
    private long rtwRevision=-1;
    private String riftReason="effective sky programs not checked";
    private int cloudPrograms;
    private boolean cloudProfiling;
    private final Map<Object,com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry> cloudTimers=new IdentityHashMap<>();
    public boolean beginCloudTiming(Object stage,String identity){
        if(com.iridium126.createmanaindustry.client.allaystorm.rift.SkyRenderScope.active())return false;
        var timer=cloudTimers.get(stage);
        if(timer==null){if(cloudTimers.size()>=8)return false;timer=new com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry().named("iris.whole-stage."+identity);cloudTimers.put(stage,timer);}
        timer.poll();timer.begin(true,true,com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.renderFrameToken(),-1);return true;
    }
    public boolean samplingCloudTiming() {
        return cloudProfiling || com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages.active();
    }

    public void finishFrameTiming() {
        if (!cloudProfiling) clearCloudTimers();
    }

    public void pollFrameTiming() {
        cloudTimers.values().forEach(com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry::poll);
    }

    private void clearCloudTimers() {
        cloudTimers.values().forEach(com.iridium126.createmanaindustry.client.gpu.profile.GpuPassTelemetry::close);
        cloudTimers.clear();
    }
    public void endCloudTiming(Object stage,boolean publish){var timer=cloudTimers.get(stage);if(timer!=null)timer.end(publish);}
    public void cloudProfiling(boolean enabled){com.iridium126.createmanaindustry.client.allaystorm.rift.AllaySkyProvider.cloudProfiling(enabled);clearCloudTimers();cloudProfiling=enabled;}
    public String cloudTimingReport(){
        var out=new StringBuilder("native whole stages (not cloud-only), profiling="+cloudProfiling);int i=0;
        for(var timer:cloudTimers.values())out.append("; stage ").append(++i).append(": ").append(timer.report());
        return out.toString();
    }
    public void linkedCloudProgram(){cloudPrograms++;}
    public void compilationFailed(String program,RuntimeException error){
        String message=Objects.toString(error.getMessage(),error.getClass().getSimpleName()).lines().findFirst().orElse("compile failed");
        failure="program="+program+" "+message.substring(0,Math.min(message.length(),240));
    }
    private ShaderPackSession(Path root,ShaderPackInventory inventory,boolean bypass){this(root,inventory,bypass,false);}
    private ShaderPackSession(Path root,ShaderPackInventory inventory,boolean bypass,boolean omitClouds) {
        this.root=root;this.inventory=inventory;
        patch=bypass?ShaderPatchPlan.disabled("unmodified retry"):ShaderPatchPlan.prepare(inventory);
        var combined=new TreeMap<>(inventory.sources());combined.putAll(patch.edits());
        rift=bypass?NativeRiftPatchPlan.disabled("unmodified retry"):NativeRiftPatchPlan.prepare(ShaderPackInventory.of(combined));
        combined.putAll(rift.edits());
        clouds=(bypass||omitClouds)?StormCloudDensityPatchPlan.disabled(omitClouds?"density candidate excluded after compilation failure; sky retained":"unmodified retry"):StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(combined),rift.family());
        combined.putAll(clouds.edits());
        capabilities=PackCapabilities.detect(inventory,patch);
        xessFgPack = XessFgPack.detect(inventory, rift.family());
        dlssPack = bypass ? null : DlssPack.detect(ShaderPackInventory.of(combined), xessFgPack);
        xessFgHandDeformation = xessFgPack != null && xessFgPack.hasHandDeformation(inventory);
        iterationRpRtx = !bypass && xessFgPack == XessFgPack.ITERATION_RP && IterationRpRtxContract.matches(inventory);
        var requested = ClientConfig.iterationRpRtx();
        rtxInterop = iterationRpRtx && root != null && requested.enabled()
                && com.iridium126.createmanaindustry.client.dlss.DlssRuntime.rrSourceSupport();
        rrSources = rtxInterop && requested.rayReconstruction()
                ? IterationRpRtxContract.liveRayReconstructionSources(ShaderPackInventory.of(combined)) : Map.of();
        combined.putAll(rrSources);
        nrdSources = rtxInterop && requested.nrd()
                ? IterationRpRtxContract.nrdSources(ShaderPackInventory.of(combined)) : Map.of();
        combined.putAll(nrdSources);
        dxrSources = rtxInterop && requested.dxr()
                && org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL43.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS)
                        > IterationRpRtxContract.DXR_HITS_BINDING
                ? IterationRpRtxContract.dxrSources(ShaderPackInventory.of(combined)) : Map.of();
        nativeFilterSources = rrSources.isEmpty() && nrdSources.isEmpty() ? Map.of()
                : IterationRpRtxContract.nativeFilterHistory(ShaderPackInventory.of(combined));
    }
    private static ShaderPackSession empty(){return new ShaderPackSession(null,ShaderPackInventory.of(Map.of()),true);}
    public static ShaderPackSession current(){return current;}
    static ShaderPackSession candidate(ShaderPackInventory inventory){return new ShaderPackSession(null,inventory,false);}
    public static void begin(Path root) {
        boolean bypass=bypassNext,omitClouds=omitCloudsNext;bypassNext=omitCloudsNext=false;
        String cause=retryCause;retryCause="";
        current.cloudProfiling(false);
        IrisShadowTextures.clear();
        try {current=new ShaderPackSession(root,ShaderPackInventory.read(root),bypass,omitClouds);}
        catch(Exception failure){current=empty();current.failure="inventory unavailable: "+failure.getMessage();}
        if(bypass||omitClouds)current.failure=cause;
        CreateManaIndustry.LOGGER.info(CMILog.SHADERPACK + "generation {}: {} ({})",current.generation,current.capabilities.family(),current.patch.reason());
    }
    public static void options(ShaderPackOptions options){
        current.options=options;
        if (!current.rtxInterop) return;
        var effective = new XessFgIrisOptions(options);
        current.rtxOwnsRaster = effective.number("SR_ENABLE", 0) == 0 && !effective.flag("SR_ENABLE", false)
                && !effective.flag("SCREENSHOT_MODE", false) && !effective.flag("CUSTOM_RENDER_RESOLUTION", false)
                && !effective.flag("RENDERING_MODE", false) && effective.number("FSR2_SCALE", -1) < 0;
    }
    public long generation(){return generation;}
    public long revision(){return generation*1_000_003L+revision;}
    public long pipelineRevision(){return generation*1_000_003L+pipelineRevision;}
    public ShaderPackInventory inventory(){return inventory;}
    public ShaderPatchPlan patch(){return patch;}
    public NativeRiftPatchPlan rift(){return rift;}
    public StormCloudDensityPatchPlan clouds(){return clouds;}
    public boolean riftReady(){return rift.enabled()&&riftReady;}
    public String riftReason(){return rift.enabled()?riftReason:rift.reason();}
    public void verifyRiftPrograms(net.irisshaders.iris.shaderpack.programs.ProgramSet programs) {
        riftReady=false;
        if(!rift.enabled()){riftReason=rift.reason();return;}
        for(var requirement:rift.programs()) {
            var sources=programs.getComposite(net.irisshaders.iris.shaderpack.loading.ProgramArrayId.valueOf(requirement.array()));
            var source=requirement.index()<sources.length?sources[requirement.index()]:null;
            if(source==null||!source.isValid()) {
                if(!requirement.required())continue;
                riftReason="required sky "+requirement.array()+requirement.index()+" disabled/unavailable";return;
            }
            if(!source.getFragmentSource().orElse("").contains(requirement.marker())) {
                riftReason="active "+requirement.array()+requirement.index()+" lacks rift contract "+requirement.marker();return;
            }
        }
        riftReady=true;riftReason="native "+rift.family()+" sky/celestial/cloud programs confirmed";
    }
    public PackCapabilities capabilities(){return capabilities;}
    public ShaderPackOptions options(){return options;}
    public XessFgPack xessFgPack() { return xessFgPack; }
    public DlssPack dlssPack() { return dlssPack; }
    public boolean xessFgHandDeformation() { return xessFgHandDeformation; }
    public void terrainMotionPatched() { terrainMotion = true; }
    public boolean terrainMotion() { return terrainMotion; }

    public void verifyIterationRpPrograms(net.irisshaders.iris.shaderpack.programs.ProgramSet programs) {
        if (!iterationRpRtx) return;
        var composites = programs.getComposite(net.irisshaders.iris.shaderpack.loading.ProgramArrayId.Composite);
        var pass = composites.length > 45 ? composites[45] : null;
        emptyReflectionPass = pass != null && pass.isValid() && pass.getGeometrySource().isEmpty()
                && pass.getTessControlSource().isEmpty() && pass.getTessEvalSource().isEmpty()
                && IterationRpRtxContract.emptyReflectionPass(pass.getVertexSource().orElse(""),
                        pass.getFragmentSource().orElse(""));
    }

    public boolean skipEmptyReflectionPass() {
        return emptyReflectionPass && dxrFrame;
    }

    public boolean iterationRpRtxContract() {
        return iterationRpRtx;
    }

    public boolean rrSources() { return !rrSources.isEmpty(); }
    public boolean nrdSources() { return !nrdSources.isEmpty(); }
    public boolean dxrSources() { return !dxrSources.isEmpty(); }
    public boolean rtxOwnsRaster() { return rtxOwnsRaster; }
    public void nrdStatus(String status) { nrdStatus = status; }
    public void sigmaStatus(String status) { sigmaStatus = status; }
    public void beginIterationRpRtxFrame() {
        rrPublished = nrdPublished = nrdAvailable = sigmaPublished = false;
        rayResult = null;
        dxrFrame = rrFrame = sigmaFrame = false;
        nrdFrameSignals = 0;
    }

    public void selectIterationRpRoutes(boolean dxr, boolean rr, boolean diffuse, boolean specular, boolean sigma) {
        dxrFrame = dxr;
        rrFrame = rr;
        nrdFrameSignals = rr ? 0 : (diffuse ? 1 : 0) | (specular ? 2 : 0);
        sigmaFrame = sigma;
    }

    public boolean dxrFrame() { return dxrFrame; }
    public boolean rrFrame() { return rrFrame; }
    public boolean nrdFrame(int signal) { return (nrdFrameSignals & 1 << signal) != 0; }
    public boolean nrdFrame() { return nrdFrameSignals != 0; }
    public boolean sigmaFrame() { return sigmaFrame; }

    public void nativeFilterSkipped(int signal) {
        skippedNativeFilters |= 1 << signal;
    }

    public boolean takeNativeFilterReset(int signal) {
        int bit = 1 << signal;
        boolean reset = (skippedNativeFilters & bit) != 0;
        skippedNativeFilters &= ~bit;
        return reset;
    }

    public void nrdPublished() { nrdPublished = true; }
    public void nrdAvailable(boolean available) { nrdAvailable = available; }
    public void sigmaPublished() { sigmaPublished = true; }
    public void dxrResult(DxrResult result) {
        rayResult = result;
    }

    public List<ImageInformation> customImages(List<ImageInformation> stock) {
        return rtxOwnsRaster ? IterationRpRtxContract.addGuideImages(stock, rrSources(), nrdSources()) : stock;
    }

    public void rrStatus(String status) { rrStatus = status; }
    public void reconstructionFailed(String reason) {
        rrStatus = "frame discarded; native next: " + reason;
    }

    public void worldFrameDiscarded() {
        rrHistory = true;
        skippedNativeFilters = 3;
    }
    public boolean finishIterationRpResolve(boolean rrResolved, boolean dlssResolved) {
        boolean reset = rrHistory && !dlssResolved;
        rrPublished = rrResolved;
        rrHistory = dlssResolved;
        return reset;
    }
    public void rayStatus(String status) { rayError = status; }

    private String rayStatus() {
        if (!rayError.isEmpty()) return rayError;
        return rayResult == null ? "not reached" : rayResult.description;
    }

    public ShaderPackStatusReport.Section iterationRpRtxStatus() {
        var requested = ClientConfig.iterationRpRtx();
        boolean skip = skipEmptyReflectionPass();
        boolean active = requested.rayReconstruction() && rrPublished || requested.nrd() && (nrdPublished || sigmaPublished)
                || requested.dxr() && dxrFrame;
        String reason = !rtxInterop ? "NVIDIA GL/D3D12 interop unavailable"
                : !rtxOwnsRaster ? "pack options retain control of the scene raster"
                : active ? "RTX selected for the current frame" : "native routes selected for the current frame";
        String inactive = rtxInterop && rtxOwnsRaster ? "required shader or interop path unavailable" : reason;
        String radiance = rrPublished && nrdAvailable && !nrdPublished ? "RR owns radiance; NRD radiance idle" : nrdStatus;
        return new ShaderPackStatusReport.Section("IterationRP RTX",
                !requested.enabled() ? ShaderPackStatusReport.State.OFF : active ? ShaderPackStatusReport.State.ACTIVE
                        : ShaderPackStatusReport.State.FALLBACK,
                "Iris", requested.enabled() ? reason : "all RTX features disabled",
                ShaderPackStatusReport.field("composite45", skip ? "empty draw skipped" : "Iris schedule"),
                ShaderPackStatusReport.field("RR", !requested.rayReconstruction() ? "disabled" : rrSources() && rtxOwnsRaster ? rrStatus : inactive),
                ShaderPackStatusReport.field("NRD", !requested.nrd() ? "disabled" : nrdSources() && rtxOwnsRaster ? radiance : inactive),
                ShaderPackStatusReport.field("SIGMA", !requested.nrd() ? "disabled" : nrdSources() && rtxOwnsRaster ? sigmaStatus : inactive),
                ShaderPackStatusReport.field("DXR", !requested.dxr() ? "disabled" : dxrSources() && rtxOwnsRaster ? rayStatus() : inactive));
    }
    /** A cached inventory is not evidence that its pipeline is still rendering. */
    public boolean ownsPipeline(Object active){
        return this==current&&active!=null&&pipeline==active&&root!=null
                &&(!(active instanceof RiftIrisPipeline iris)||iris.cmi$riftGeneration()==generation);
    }
    public void observe(Object pipeline,int width,int height) {
        if(this.pipeline!=pipeline)pipelineRevision++;
        if(this.pipeline!=pipeline||this.width!=width||this.height!=height){this.pipeline=pipeline;this.width=width;this.height=height;revision++;}
    }
    public void verifyNativePrograms(net.irisshaders.iris.shaderpack.programs.ProgramSet programs){
        if(nativeRevision==revision())return;
        nativeRevision=revision();nativeReady=false;nativeGamma=1;
        var contract=capabilities.nativeScene();
        if(contract==null){nativeReady=true;nativeReason="existing native contract";return;}
        var composites=programs.getComposite(net.irisshaders.iris.shaderpack.loading.ProgramArrayId.Composite);
        int index=contract.compositeIndex();
        if(index>=composites.length||composites[index]==null||!composites[index].isValid()){nativeReason="native composite"+index+" disabled/unavailable";return;}
        String source=composites[index].getFragmentSource().orElse("");
        if(!contract.acceptsActiveSource(source)){nativeReason="effective composite"+index+" no longer satisfies "+contract.id();return;}
        for(var replacement:programs.getPackDirectives().getTextureMap().keySet())if(replacement.first().equals("colortex"+contract.buffer())&&replacement.second()==net.irisshaders.iris.gl.texture.TextureType.TEXTURE_2D&&replacement.third()==net.irisshaders.iris.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL){nativeReason="native scene sampler overridden by custom 2D texture";return;}
        if(!programs.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings().containsKey(contract.buffer())){nativeReason="native colortex"+contract.buffer()+" not declared by active pipeline";return;}
        nativeGamma=contract.effectiveGamma();nativeReady=true;nativeReason="effective composite"+index+" confirmed; colortex"+contract.buffer()+" gamma="+nativeGamma;
    }
    public boolean nativeReady(){return capabilities.nativeScene()==null||nativeReady;}
    int rtwWarp() {
        if(rtwRevision==pipelineRevision())return rtwWarp;
        rtwRevision=pipelineRevision();rtwWarp=0;
        if(!(pipeline instanceof com.iridium126.createmanaindustry.mixin.iris.NativeSkyPipelineAccess iris))return 0;
        if(!inventory.containsCode("Lib/Uniform/ShadowTransforms.glsl","textureLod\\(rtwWarp1D")
                ||!inventory.containsCode("Lib/RTWSM/SampleWarp.glsl","SampleRTWWarpSmooth"))return 0;
        for(var image:iris.cmi$images())
            if("rtwWarp1D".equals(image.getSamplerName())&&image.getTarget()==net.irisshaders.iris.gl.texture.TextureType.TEXTURE_2D)
                rtwWarp=image.getId();
        return rtwWarp;
    }
    public float nativeGamma(){return nativeGamma;}
    public String nativeReason(){return nativeReason;}
    public String transform(Path path,String original) {
        if(root==null||!path.getFileSystem().equals(root.getFileSystem())||!path.normalize().startsWith(root.normalize()))return original;
        String relative=root.relativize(path).toString();
        String effective = clouds.transform(relative,rift.transform(relative,patch.transform(relative,original)));
        String key = ShaderPackInventory.normalize(relative);
        String withGuides = nativeFilterSources.getOrDefault(key,
                dxrSources.getOrDefault(key, nrdSources.getOrDefault(key, rrSources.getOrDefault(key, effective))));
        return dlssPack == null ? withGuides : dlssPack.transform(relative, withGuides);
    }
    /** Copies maps before validation. A rejection aborts this candidate, never publishes a partial map. */
    public BlockIdMapContext apply(BlockIdMapContext original) {
        if(!patch.enabled()||patch.donorId()<0)return original;
        var blocks=new Int2ObjectLinkedOpenHashMap<List<BlockEntry>>(original.blockProperties());
        var items=new Object2IntOpenHashMap<NamespacedId>(original.itemIds());items.defaultReturnValue(-1);
        var donor=blocks.get(patch.donorId());var replacement=blocks.get(patch.replacementId());
        if(donor==null||donor.isEmpty()||replacement==null||replacement.isEmpty())throw reject("effective donor mapping absent");
        var merged=new ArrayList<>(replacement);merged.addAll(donor);blocks.put(patch.replacementId(),List.copyOf(merged));
        for(var entry:items.object2IntEntrySet())if(entry.getIntValue()==patch.donorId())entry.setValue(patch.replacementId());
        mapsApplied=true;return new BlockIdMapContext(blocks,items);
    }
    private IllegalStateException reject(String reason){failure=reason;return new IllegalStateException("CMI shader patch rejected: "+reason);}
    public boolean requestUnmodifiedRetry() {
        if((!patch.enabled()&&!rift.enabled()&&!clouds.enabled()&&dlssPack==null)||retryUsed)return false;
        retryUsed=true;bypassNext=true;retryCause="candidate source/material loading failed; see Iris log";return true;
    }
    public static void finishRetry(){bypassNext=omitCloudsNext=false;retryCause="";}
    public ShaderPackStatusReport.Section packStatus(boolean active) {
        var state=!active?(Iris.getCurrentPack().isPresent()?ShaderPackStatusReport.State.PENDING:ShaderPackStatusReport.State.OFF):
                !failure.isEmpty()?ShaderPackStatusReport.State.FALLBACK:ShaderPackStatusReport.State.ACTIVE;
        return new ShaderPackStatusReport.Section("Pack",state,state==ShaderPackStatusReport.State.OFF?"none":Iris.getCurrentPackName(),active?failure:"",
                ShaderPackStatusReport.field("session",generation+" / revision "+revision),
                ShaderPackStatusReport.field("source",inventory.digest().substring(0,12)),
                ShaderPackStatusReport.field("capability",capabilities.family()),
                ShaderPackStatusReport.field("colored light",mapsApplied?"applied":patch.reason()),
                ShaderPackStatusReport.field("attachments",inventory.colorBuffers().stream().map(ShaderPackStatusReport::buffer).collect(java.util.stream.Collectors.joining(", "))),
                ShaderPackStatusReport.field("scene encoding",capabilities.worldPath()+"; scene="+ShaderPackStatusReport.buffer(capabilities.sceneBuffer())+"; gamma="+nativeGamma),
                ShaderPackStatusReport.field("native program",nativeReason));
    }
    public ShaderPackStatusReport.Section skyStatus(boolean active) {
        boolean failed=active&&!failure.isEmpty();
        var fields=new ArrayList<ShaderPackStatusReport.Field>(List.of(
                ShaderPackStatusReport.field("sky",riftReason()),
                ShaderPackStatusReport.field("cloud",clouds.reason()),
                ShaderPackStatusReport.field("linked cloud programs",cloudPrograms),
                ShaderPackStatusReport.field("cloud timing",cloudTimers.isEmpty()?"unmeasured":cloudTimingReport())));
        fields.addAll(com.iridium126.createmanaindustry.client.allaystorm.rift.AllaySkyProvider.diagnosticsFields());
        var frame=com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame.current();
        if(frame!=null)fields.add(ShaderPackStatusReport.field("render frame",frame.number()+"; generation="+frame.generation()+"; "+frame.width()+"x"+frame.height()));
        if(active&&Iris.getPipelineManager().getPipelineNullable() instanceof RiftIrisPipeline p)
            fields.add(ShaderPackStatusReport.field("target sky",p.cmi$targetSkyReport()));
        return new ShaderPackStatusReport.Section("Sky/Cloud",failed||active&&!rift.enabled()?ShaderPackStatusReport.State.FALLBACK:
                active&&riftReady()?ShaderPackStatusReport.State.ACTIVE:active?ShaderPackStatusReport.State.PENDING:ShaderPackStatusReport.State.INACTIVE,
                active?rift.family()+" / "+clouds.family():"vanilla",failed?failure:active&&!rift.enabled()?riftReason():"",fields);
    }
    /** Iris calls this factory later than source loading; compiled-program failure retries the original pack once. */
    public static void pipelineFailed() {
        ShaderPackSession failed=current;
        if((!failed.patch.enabled()&&!failed.rift.enabled()&&!failed.clouds.enabled()&&failed.dlssPack==null)||failed.retryUsed)return;
        failed.retryUsed=true;
        net.minecraft.client.Minecraft.getInstance().tell(()->{
            if(current!=failed||Iris.getCurrentPack().isEmpty())return;
            if(failed.clouds.enabled()){
                omitCloudsNext=true;retryCause="density candidate pipeline compilation failed; retry sky without density; "+failed.failure;
            }else{
                bypassNext=true;retryCause="candidate pipeline compilation failed; original pack restored; "+failed.failure;
            }
            try {Iris.reload();}catch(Exception failure){CreateManaIndustry.LOGGER.warn(CMILog.SHADERPACK + "unmodified reload failed",failure);}
            finally {finishRetry();}
        });
    }
}
