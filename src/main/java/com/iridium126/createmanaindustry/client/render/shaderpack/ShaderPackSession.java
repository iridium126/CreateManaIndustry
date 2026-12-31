package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.option.ShaderPackOptions;
import java.nio.file.Path;
import java.util.*;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/** One loading/pipeline generation. All source IO is performed by begin(), never by draw callers. */
public final class ShaderPackSession {
    private static long sequence;
    private static boolean bypassNext,omitCloudsNext;
    private static String retryCause="";
    private static ShaderPackSession current=empty();
    private final long generation=++sequence;
    private final Path root;
    private final ShaderPackInventory inventory;
    private final ShaderPackProfile profile;
    private boolean terrainMotion;
    private ShaderPackOptions options;
    private Object pipeline;
    private int width=-1,height=-1;
    private long revision, pipelineRevision;
    private boolean retryUsed;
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
        profile=ShaderPackProfile.resolve(inventory,bypass,omitClouds);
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
        CreateManaIndustry.LOGGER.info(CMILog.SHADERPACK + "generation {}: {} ({})",current.generation,current.profile.capabilities().family(),current.profile.capabilities().evidence());
    }
    public static void options(ShaderPackOptions options){current.options=options;}
    public long generation(){return generation;}
    public long revision(){return generation*1_000_003L+revision;}
    public long pipelineRevision(){return generation*1_000_003L+pipelineRevision;}
    public ShaderPackInventory inventory(){return inventory;}
    public ShaderPackProfile profile(){return profile;}
    public RawLayerPatchPlan rawLayers(){return profile.rawLayers();}
    public NativeRiftPatchPlan rift(){return profile.rift();}
    public StormCloudDensityPatchPlan clouds(){return profile.clouds();}
    public boolean riftReady(){return profile.rift().enabled()&&riftReady;}
    public String riftReason(){return profile.rift().enabled()?riftReason:profile.rift().reason();}
    public void verifyRiftPrograms(net.irisshaders.iris.shaderpack.programs.ProgramSet programs) {
        riftReady=false;
        var rift=profile.rift();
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
    public PackCapabilities capabilities(){return profile.capabilities();}
    public ShaderPackOptions options(){return options;}
    public XessFgPack xessFgPack() { return profile.xessFg(); }
    public DlssPack dlssPack() { return profile.dlss(); }
    public boolean xessFgHandDeformation() { return profile.xessFgHandDeformation(); }
    public void terrainMotionPatched() { terrainMotion = true; }
    public boolean terrainMotion() { return terrainMotion; }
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
        var capabilities=profile.capabilities();
        var primary=capabilities.nativeScene();
        if(primary==null){nativeReady=true;nativeReason="existing native contract";return;}
        var variants=capabilities.nativeSceneVariants().isEmpty()?List.of(primary):capabilities.nativeSceneVariants();
        var composites=programs.getComposite(net.irisshaders.iris.shaderpack.loading.ProgramArrayId.Composite);
        String failure=null;
        for(var contract:variants){
            int index=contract.compositeIndex();
            if(index>=composites.length||composites[index]==null||!composites[index].isValid()){
                if(failure==null)failure="native composite"+index+" disabled/unavailable";
                continue;
            }
            String source=composites[index].getFragmentSource().orElse("");
            if(!contract.acceptsActiveSource(source)){
                if(failure==null)failure="effective composite"+index+" no longer satisfies "+contract.id();
                continue;
            }
            boolean overridden=false;
            for(var replacement:programs.getPackDirectives().getTextureMap().keySet())
                if(replacement.first().equals("colortex"+contract.buffer())
                        &&replacement.second()==net.irisshaders.iris.gl.texture.TextureType.TEXTURE_2D
                        &&replacement.third()==net.irisshaders.iris.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL){
                    overridden=true;break;
                }
            if(overridden){
                if(failure==null)failure="native scene sampler overridden by custom 2D texture";
                continue;
            }
            if(!programs.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings().containsKey(contract.buffer())){
                if(failure==null)failure="native colortex"+contract.buffer()+" not declared by active pipeline";
                continue;
            }
            nativeGamma=contract.effectiveGamma();nativeReady=true;
            nativeReason="effective composite"+index+" confirmed; colortex"+contract.buffer()+" gamma="+nativeGamma
                    +(variants.size()>1?" ["+contract.id()+"]":"");
            return;
        }
        nativeReason=failure!=null?failure:"no native scene variant confirmed";
    }
    public boolean nativeReady(){return profile.capabilities().nativeScene()==null||nativeReady;}
    int rtwWarp() {
        if(rtwRevision==pipelineRevision())return rtwWarp;
        rtwRevision=pipelineRevision();rtwWarp=0;
        if(!(pipeline instanceof com.iridium126.createmanaindustry.mixin.iris.NativeSkyPipelineAccess iris))return 0;
        if(!profile.rtwWarpSource())return 0;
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
        String effective = profile.clouds().transform(relative,profile.rift().transform(relative,profile.rawLayers().transform(relative,original)));
        return profile.dlss() == null ? effective : profile.dlss().transform(relative, effective);
    }
    public boolean requestUnmodifiedRetry() {
        if(!profile.anySourcePatch()||retryUsed)return false;
        retryUsed=true;bypassNext=true;retryCause="candidate source loading failed; see Iris log";return true;
    }
    public static void finishRetry(){bypassNext=omitCloudsNext=false;retryCause="";}
    public ShaderPackStatusReport.Section packStatus(boolean active) {
        var state=!active?(Iris.getCurrentPack().isPresent()?ShaderPackStatusReport.State.PENDING:ShaderPackStatusReport.State.OFF):
                !failure.isEmpty()?ShaderPackStatusReport.State.FALLBACK:ShaderPackStatusReport.State.ACTIVE;
        var caps=profile.capabilities();
        return new ShaderPackStatusReport.Section("Pack",state,state==ShaderPackStatusReport.State.OFF?"none":Iris.getCurrentPackName(),active?failure:"",
                ShaderPackStatusReport.field("session",generation+" / revision "+revision),
                ShaderPackStatusReport.field("source",inventory.digest().substring(0,12)),
                ShaderPackStatusReport.field("capability",caps.family()),
                ShaderPackStatusReport.field("attachments",inventory.colorBuffers().stream().map(ShaderPackStatusReport::buffer).collect(java.util.stream.Collectors.joining(", "))),
                ShaderPackStatusReport.field("scene encoding",caps.worldPath()+"; scene="+ShaderPackStatusReport.buffer(caps.sceneBuffer())+"; gamma="+nativeGamma),
                ShaderPackStatusReport.field("native program",nativeReason),
                ShaderPackStatusReport.field("coverage",profile.coverage().summary()),
                ShaderPackStatusReport.field("coverage detail",String.join("; ",profile.coverage().lines())));
    }
    public ShaderPackStatusReport.Section skyStatus(boolean active) {
        boolean failed=active&&!failure.isEmpty();
        var rift=profile.rift();var clouds=profile.clouds();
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
        if(!failed.profile.anySourcePatch()||failed.retryUsed)return;
        failed.retryUsed=true;
        net.minecraft.client.Minecraft.getInstance().tell(()->{
            if(current!=failed||Iris.getCurrentPack().isEmpty())return;
            if(failed.profile.clouds().enabled()){
                omitCloudsNext=true;retryCause="density candidate pipeline compilation failed; retry sky without density; "+failed.failure;
            }else{
                bypassNext=true;retryCause="candidate pipeline compilation failed; original pack restored; "+failed.failure;
            }
            try {Iris.reload();}catch(Exception failure){CreateManaIndustry.LOGGER.warn(CMILog.SHADERPACK + "unmodified reload failed",failure);}
            finally {finishRetry();}
        });
    }
}
