package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.allaystorm.visual.StormVisualProbe;
import com.iridium126.createmanaindustry.client.dlss.DlssRuntime;
import com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame;
import com.iridium126.createmanaindustry.accessor.CMIPackageIrisPipeline;
import com.iridium126.createmanaindustry.mixin.iris.NativeSkyPipelineAccess;
import net.minecraft.client.Minecraft;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import java.util.*;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/** Native before-composite and generic after-composite routes share one once-per-frame dispatcher. */
public final class IrisWorldEffects {
    private static final class Entry {
        final WorldEffectPass pass;
        long updated=-1,drawn=-1,failed=-1;
        long prepareNanos=-1,session=-1;
        String path="idle",error="",reason="",lastReport="";
        Entry(WorldEffectPass pass){this.pass=pass;}
    }
    private static final Map<String,Entry> passes=new LinkedHashMap<>();
    private static long lastLog;
    private IrisWorldEffects(){}
    public static void register(WorldEffectPass pass){passes.putIfAbsent(pass.id(),new Entry(pass));}
    public static boolean shaderPackActive(){
        return CreateManaIndustry.IRIS_ACTIVE&&Iris.getCurrentPack().isPresent()
                &&Iris.getPipelineManager().getPipelineNullable() instanceof net.irisshaders.iris.pipeline.IrisRenderingPipeline;
    }
    public static void render(){render(false,0);}
    public static void renderBaseline(){render(true,0);}
    /** The active composite has already written the chosen main/alt colortex6. Its FBO stays bound. */
    public static void renderLinearComposite(int depth){
        if(depth!=0)render(false,depth);
    }
    /** The speculative scene was discarded. Draw onto the restored scene with the same prepared sources. */
    public static void replayLinearComposite(int depth){
        if(depth==0)return;
        long frame=ClientGpuScene.INSTANCE.renderFrameToken();
        for(Entry entry:passes.values())
            if(entry.drawn==frame&&entry.path.equals(PackCapabilities.WorldPath.LINEAR_BLEND.name()))entry.drawn=-1;
        render(false,depth);
    }
    private static void render(boolean baselineStage,int compositeDepth){
        var mc=Minecraft.getInstance();
        if(mc.level==null || !ClientGpuScene.INSTANCE.primaryLevelFrame() || RiftRenderFrame.auxiliary())return;
        if(CreateManaIndustry.IRIS_ACTIVE&&ShadowRenderingState.areShadowsCurrentlyBeingRendered())return;
        long frame=ClientGpuScene.INSTANCE.renderFrameToken();
        if(frame<=0)return;
        boolean iris=shaderPackActive();
        Object pipeline=iris?Iris.getPipelineManager().getPipelineNullable():null;
        var sceneTarget = DlssRuntime.irisSceneTarget();
        var size = sceneTarget != null ? sceneTarget : mc.getMainRenderTarget();
        ShaderPackSession.current().observe(pipeline, size.width, size.height);
        if(pipeline instanceof CMIPackageIrisPipeline bridge)ShaderPackSession.current().verifyNativePrograms(bridge.cmi$packageProgramSet());
        var capability=ShaderPackSession.current().capabilities();
        for(Entry entry:passes.values()){
            if(entry.session!=ShaderPackSession.current().generation()){entry.session=ShaderPackSession.current().generation();entry.updated=entry.drawn=entry.failed=-1;entry.path="pending";entry.error="";entry.reason="";}
            var pass=entry.pass;
            if(!pass.enabled().getAsBoolean()){entry.path="inactive";entry.reason="effect disabled/no sources";continue;}
            var path=iris&&!StormVisualProbe.baseline()?capability.worldPath():PackCapabilities.WorldPath.BASELINE;
            String reason=StormVisualProbe.baseline()?"forced baseline":!iris?"vanilla":capability.evidence();
            if(path!=PackCapabilities.WorldPath.BASELINE&&!ShaderPackSession.current().nativeReady()){path=PackCapabilities.WorldPath.BASELINE;reason=ShaderPackSession.current().nativeReason();}
            else if(path!=PackCapabilities.WorldPath.BASELINE&&capability.nativeScene()!=null)reason=ShaderPackSession.current().nativeReason();
            if(baselineStage&&path!=PackCapabilities.WorldPath.BASELINE&&entry.drawn!=frame){
                if(entry.failed!=frame)entry.error="native world window not reached";
                reason="native window unavailable: "+entry.error;
                path=PackCapabilities.WorldPath.BASELINE;
            }
            if(entry.failed==frame){path=PackCapabilities.WorldPath.BASELINE;reason="native attempt failed: "+entry.error;}
            if(baselineStage!=(path==PackCapabilities.WorldPath.BASELINE)
                    || (path==PackCapabilities.WorldPath.LINEAR_BLEND)!=(compositeDepth!=0)
                    ||entry.drawn==frame)continue;
            try {
                if(entry.updated!=frame){
                    entry.updated=frame;
                    long start=GpuTimingObserver.active()?System.nanoTime():0;
                    pass.update().run();
                    entry.prepareNanos=start==0?-1:System.nanoTime()-start;
                }
                if(!pass.enabled().getAsBoolean())continue;
                int color=0, depth=compositeDepth, width=size.width, height=size.height;
                if(path==PackCapabilities.WorldPath.BASELINE){
                    var main=mc.getMainRenderTarget();
                    color=main.getColorTextureId();depth=main.getDepthTextureId();width=main.width;height=main.height;
                }else if(path!=PackCapabilities.WorldPath.LINEAR_BLEND){
                    if(!(pipeline instanceof NativeSkyPipelineAccess bridge)
                            || !(pipeline instanceof net.irisshaders.iris.pipeline.IrisRenderingPipeline nativePipeline)){
                        entry.failed=frame;entry.error="native framebuffer bridge unavailable";continue;
                    }
                    int attachment=path==PackCapabilities.WorldPath.RAW?(pass.mist()?capability.mistBuffer():capability.glowBuffer()):capability.sceneBuffer();
                    var target=bridge.cmi$targets().getOrCreate(attachment);
                    color=nativePipeline.getFlippedAfterTranslucent().contains(attachment)?target.getAltTexture():target.getMainTexture();
                    depth=bridge.cmi$targets().getDepthTexture();width=target.getWidth();height=target.getHeight();
                }
                if(WorldEffectRenderer.draw(pass,path,color,depth,width,height,iris)){
                    entry.drawn=frame;entry.path=path.name();entry.reason=reason;
                    if(entry.failed!=frame&&!reason.startsWith("native window unavailable"))entry.error="";
                    String report=entry.session+"/"+entry.path+"/"+reason+"/"+entry.error;
                    if(!report.equals(entry.lastReport)){entry.lastReport=report;CreateManaIndustry.LOGGER.info(CMILog.EFFECTS + "{}={} reason={}{}",pass.id(),path,reason,entry.error.isEmpty()?"":"; "+entry.error);}
                }
                else {entry.failed=frame;entry.error=WorldEffectRenderer.failure();}
            }catch(RuntimeException|LinkageError failure){
                entry.failed=frame;entry.error=failure.toString();
                long now=System.currentTimeMillis();if(now-lastLog>5000){lastLog=now;CreateManaIndustry.LOGGER.warn(CMILog.EFFECTS + "world effect {} failed",pass.id(),failure);}
            }
        }
    }
    public static ShaderPackStatusReport.Section diagnostics(){
        var fields=new ArrayList<ShaderPackStatusReport.Field>();var paths=new ArrayList<String>();var reasons=new ArrayList<String>();
        boolean active=false,pending=false,fallback=false;
        for(Entry e:passes.values()){
            if(e.pass.probe())continue;
            boolean current=e.session==ShaderPackSession.current().generation();
            String path=current?e.path:"pending";
            paths.add(e.pass.id()+"="+path);
            boolean running=current&&e.drawn>=0&&!path.equals("inactive");active|=running;pending|=path.equals("pending");
            if(current&&!path.equals("inactive")&&(!e.error.isEmpty()||running&&path.equals("BASELINE")&&!e.reason.equals("vanilla"))){fallback=true;reasons.add(e.pass.id()+": "+(e.error.isEmpty()?e.reason:e.error));}
            fields.add(ShaderPackStatusReport.field(e.pass.id()+" reason",current?e.reason:"awaiting current session"));
            fields.add(ShaderPackStatusReport.field(e.pass.id()+" CPU prepare",ShaderPackStatusReport.milliseconds(current&&e.updated>=0&&e.prepareNanos>=0,e.prepareNanos/1e6)));
            fields.add(ShaderPackStatusReport.field(e.pass.id()+" GPU copy+draw",ShaderPackStatusReport.milliseconds(current&&WorldEffectRenderer.gpuSampled(e.pass.id()),WorldEffectRenderer.gpuMs(e.pass.id()))));
        }
        return new ShaderPackStatusReport.Section("World",fallback?ShaderPackStatusReport.State.FALLBACK:active?ShaderPackStatusReport.State.ACTIVE:pending?ShaderPackStatusReport.State.PENDING:ShaderPackStatusReport.State.INACTIVE,
                String.join("; ",paths),String.join("; ",reasons),fields);
    }
    public static void reload(){WorldEffectRenderer.close();for(Entry e:passes.values()){e.updated=e.drawn=e.failed=-1;e.path="reloading";e.error="";e.reason="resource reload";e.lastReport="";}}
    public static void clear(){reload();}
}
