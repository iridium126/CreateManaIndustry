package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.profile.GpuTimestampRing;
import com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.mojang.blaze3d.systems.RenderSystem;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderResources;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime;
import com.iridium126.createmanaindustry.client.render.mist.MistClientHandler;
import com.iridium126.createmanaindustry.client.render.mist.MistOcclusion;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import net.minecraft.client.Minecraft;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import org.lwjgl.opengl.*;

/** CMI-owned compositor for native HDR and display-space targets. */
public final class WorldEffectRenderer {
    private static final SceneColorCopy sceneCopy=new SceneColorCopy();
    private static final MistRenderTargets mistTargets = new MistRenderTargets();
    private static final org.joml.Matrix4f projection = new org.joml.Matrix4f();
    private static int colorSampler,rawSampler,vao,framebuffer,framebufferColor;
    private static final java.util.Map<String, WorldEffectProgram> programs = new java.util.HashMap<>();
    private static final String SCREEN_VERTEX = """
            #version 450 core
            out vec2 texCoord;
            void main() {
                vec2 position = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                texCoord = position;
                gl_Position = vec4(position * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    private static String failure="";
    private static final java.util.Map<String,GpuTimestampRing> timers=new java.util.LinkedHashMap<>();
    private WorldEffectRenderer(){}
    private static WorldEffectProgram program(String name) {
        return programs.computeIfAbsent(name, key -> {
            var source = GpuShaderResources.loader(CreateManaIndustry.MODID, "shaders/worldeffects/");
            return new WorldEffectProgram(GpuShaderCompiler.graphics(key, SCREEN_VERTEX, source.apply(key + ".fsh")));
        });
    }

    private static void screenTriangle() {
        if (vao == 0) vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private static int bindColorTarget(int color) {
        if (framebuffer == 0) framebuffer = GL45.glCreateFramebuffers();
        if (framebufferColor != color) {
            GL45.glNamedFramebufferTexture(framebuffer, GL30.GL_COLOR_ATTACHMENT0, color, 0);
            if (GL45.glCheckNamedFramebufferStatus(framebuffer, GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Incomplete world-effect color framebuffer");
            framebufferColor = color;
        }
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        return framebuffer;
    }
    public static boolean draw(WorldEffectPass pass,PackCapabilities.WorldPath path,int color,int depth,int width,int height,boolean iris) {
        var scope=ParticleFrameStages.active()?ParticleFrameStages.begin("world.effect.whole."+pass.id()):null;boolean success=false;
        try{boolean result=drawInternal(pass,path,color,depth,width,height,iris);success=true;return result;}finally{if(scope!=null)scope.end(success);}
    }
    private static boolean drawInternal(WorldEffectPass pass,PackCapabilities.WorldPath path,int color,int depth,int w,int h,boolean iris) {
        failure="";
        if (!GL.getCapabilities().OpenGL45) return unavailable("OpenGL 4.5 required");
        boolean packLinear=path==PackCapabilities.WorldPath.LINEAR_BLEND;
        boolean linear=packLinear||path==PackCapabilities.WorldPath.BASELINE;
        if(!GL11.glIsTexture(depth)||w<=0||h<=0)return unavailable("scene depth texture unavailable");
        if(packLinear){
            if(GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)==0
                    ||GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE)!=GL11.GL_TEXTURE)
                return unavailable("native draw color attachment is not a texture");
            color=GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
            w=GL45.glGetTextureLevelParameteri(color,0,GL11.GL_TEXTURE_WIDTH);
            h=GL45.glGetTextureLevelParameteri(color,0,GL11.GL_TEXTURE_HEIGHT);
        }
        if(!GL11.glIsTexture(color))return unavailable("draw color texture unavailable");
        var raster=packLinear?linearRaster(w,h):null;
        if(packLinear&&raster==null)return unavailable("active IterationRP raster coordinates unavailable");
        int rasterWidth=raster==null?w:Math.round(w*raster.scaleX());
        int rasterHeight=raster==null?h:Math.round(h*raster.scaleY());
        if(rasterWidth<=0||rasterHeight<=0||rasterWidth>w||rasterHeight>h)return unavailable("world-effect raster is outside the scene target");
        if(!ClientGpuScene.INSTANCE.worldEffectViewProjection(projection))return unavailable("main camera snapshot unavailable");
        boolean impact=pass.id().equals("geode_impact");
        float scaleX=raster==null?1:raster.scaleX(), scaleY=raster==null?1:raster.scaleY();
        float jitterX=raster==null?0:raster.jitterX()/rasterWidth;
        float jitterY=raster==null?0:raster.jitterY()/rasterHeight;
        if (impact && !GeodeImpactRuntime.INSTANCE.prepareForComposition(depth,rasterWidth,rasterHeight,scaleX,scaleY,jitterX,jitterY))
            return unavailable("geode impact volume unavailable");
        var coverage=pass.mist()?MistClientHandler.coverage(projection,Minecraft.getInstance().gameRenderer.getMainCamera().getPosition(),rasterWidth,rasterHeight):null;
        var region=pass.mist()?coverage==null?null:coverage.bounds()
                :impact?GeodeImpactRuntime.INSTANCE.screenBounds(projection,rasterWidth,rasterHeight)
                :new ScreenEffectBounds.Rect(0,0,rasterWidth,rasterHeight);
        if(region==null)return true;
        boolean half=coverage!=null && coverage.half();
        boolean timed=false,completed=false;
        boolean profile=GpuTimingObserver.active();
        var timer=profile?timers.computeIfAbsent(pass.id(),id->new GpuTimestampRing(4,null,(frame,generation,ms)->GpuTimingObserver.sample("world.effect."+id,frame,generation,Double.NaN,ms))):null;
        long sourceFrame=profile?ClientGpuScene.INSTANCE.renderFrameToken():0;long cpuBegan=profile?System.nanoTime():0;
        try(var state=new WorldEffectState(true,pass.mist()?13:8,half,pass.mist())) {
            WorldEffectProgram shader=program(pass.shader());
            WorldEffectProgram bloom=!iris && impact?program("geode_impact_bloom"):null;
            if (pass.mist()) MistOcclusion.prepare(coverage,sourceFrame);
            int target=bindColorTarget(color);
            timed=timer!=null&&timer.begin(true,sourceFrame,-1);
            int exposure=-1;
            var effects=ShaderPackSession.current().capabilities().effects();
            var exposureContract=effects.exposure();
            if(exposureContract.mode()==1){exposure=com.iridium126.createmanaindustry.client.render.mist.MistExposureSource.acquireExposureTexture(exposureContract.buffer());GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,target);if(!GL11.glIsTexture(exposure))return unavailable("native exposure texture unavailable");}
            RenderSystem.activeTexture(GL13.GL_TEXTURE0);int copy=linear?0:sceneCopy.capture(w,h,region);
            RenderSystem.viewport(0,0,rasterWidth,rasterHeight);
            GL30.glDisablei(GL11.GL_BLEND,0);
            RenderSystem.disableDepthTest();RenderSystem.depthMask(false);RenderSystem.disableCull();
            GL30.glColorMaski(0,true,true,true,true);
            scissor(region);
            if(linear){
                GL30.glEnablei(GL11.GL_BLEND,0);
                GL40.glBlendEquationSeparatei(0,GL14.GL_FUNC_ADD,GL14.GL_FUNC_ADD);
                GL40.glBlendFuncSeparatei(0,GL11.GL_ONE,GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ZERO,GL11.GL_ONE);
            }
            com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(shader.id());
            if(!com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene.INSTANCE.applyWorldEffectCamera(shader))return unavailable("main camera snapshot unavailable");
            bind(shader,"DiffuseSampler0",0,copy);bind(shader,"DiffuseDepthSampler",1,depth);
            setInt(shader,"ExposureMode",exposureContract.mode());
            setInt(shader,"ExposureBound",exposure>0?1:0);bind(shader,"ExposureSampler",3,Math.max(0,exposure));
            var ep=shader.getUniform("ExposureParams");
            if(ep!=null){
                if(exposureContract.mode()==1)ep.setVector(exposureContract.texelX(),exposureContract.texelY(),exposureContract.storageScale(),0);
                else if(exposureContract.mode()==2)ep.setVector(exposureContract.compensationScale(),0,0,0);
                else ep.setVector(1,0,0,0);
            }
            var exposureRange=shader.getUniform("ExposureRange");
            if(exposureRange!=null)exposureRange.setVector(exposureContract.minScale(),exposureContract.maxScale(),0,0);
            setInt(shader,"MistTargetMode",linear?4:path==PackCapabilities.WorldPath.RAW?3:path==PackCapabilities.WorldPath.TRANSLUCENT?1:0);
            setInt(shader,"OutputMode",linear?3:path==PackCapabilities.WorldPath.RAW?2:path==PackCapabilities.WorldPath.TRANSLUCENT?1:0);
            var radiance=shader.getUniform("CmiRadianceScale");if(radiance!=null)radiance.setFloat(effects.radiance().scale(pass));
            var coordinates=shader.getUniform("CmiSceneRaster");
            if(coordinates!=null)coordinates.setVector(scaleX,scaleY,jitterX,jitterY);
            var sceneGamma=shader.getUniform("CmiSceneGamma");if(sceneGamma!=null)sceneGamma.setFloat(path==PackCapabilities.WorldPath.SCENE?ShaderPackSession.current().nativeGamma():1);
            int warp=packLinear&&pass.mist()?ShaderPackSession.current().rtwWarp():0;
            boolean shadow=iris&&path!=PackCapabilities.WorldPath.BASELINE&&pass.mist()
                    &&(ClientConfig.mistTyndallStrength>0 || ClientConfig.mistDebugShadow)
                    &&(warp!=0||ShadowDistortionRegistry.recognized())
                    &&GL11.glIsTexture(IrisShadowTextures.getShadowDepthTextureId());
            setInt(shader,"ShadowMapBound",shadow?1:0);setInt(shader,"ShadowMap1Bound",0);setInt(shader,"ColoredShadows",0);
            if(shadow){
                int id=IrisShadowTextures.getShadowDepthTextureId();bind(shader,"ShadowMap0",2,id);
                var resolution=shader.getUniform("ShadowMapResolution");if(resolution!=null)resolution.setFloat(GL45.glGetTextureLevelParameteri(id,0,GL11.GL_TEXTURE_WIDTH));
                var p=warp!=0?PackShadowParams.NONE:ShadowDistortionRegistry.resolveForCurrentPack();
                setInt(shader,"ShadowDistortionMode",warp!=0?6:p.glslMode());
                if(warp!=0)bind(shader,"CmiRtwWarp",7,warp);
                var bias=shader.getUniform("ShadowDistortion");if(bias!=null)bias.setFloat(p.bias());var scale=shader.getUniform("ShadowDepthScale");if(scale!=null)scale.setFloat(p.depthScale());
                var log=shader.getUniform("ShadowLogParams");if(log!=null)log.setVector(p.logK(),p.logA(),p.logB(),p.depthScale());
                var margin=shader.getUniform("ShadowMargin");if(margin!=null)margin.setFloat(p.margin());
                var sm=shader.getUniform("ShadowModelView");
                if(sm!=null)sm.setMatrix(warp!=0?iterationRpShadowView():net.irisshaders.iris.shadows.ShadowRenderer.MODELVIEW);
                var sp=shader.getUniform("ShadowProjection");if(sp!=null)sp.setMatrix(net.irisshaders.iris.shadows.ShadowRenderer.PROJECTION);
                bindShadowTransmission(shader,packLinear,path);
            }
            pass.uniforms().accept(shader);
            if(pass.mist()){
                MistOcclusion.bind(shader);
                if(!half)setInt(shader,"CmiMistPass",0);
                GpuUniforms.uniform2i(shader.id(),GpuUniforms.loc(shader.id(),"CmiMistExtent"),rasterWidth,rasterHeight);
                shader.getUniform("CmiMistEmissionScale").setFloat(effects.radiance().mistEmissionScale());
                GL45.glBindTextureUnit(6,mistTargets.uploadTiles(coverage));
                GpuUniforms.sampler(shader.id(),"CmiMistTiles",6);
                GpuUniforms.sampler(shader.id(),"CmiMistHalfVolume",8);
                GpuUniforms.sampler(shader.id(),"CmiMistHalfDepth",9);
                if(half)drawMistHalf(shader,target,rasterWidth,rasterHeight,region,linear,profile,sourceFrame);
            }
            if(half&&profile)timedMistDraw("mist.resolve",sourceFrame);
            else screenTriangle();
            if (bloom!=null) drawImpactBloom(bloom,rasterWidth,rasterHeight,region);
            completed=true;return true;
        } finally {if(timed)timer.end(completed);if(completed&&cpuBegan!=0)com.iridium126.createmanaindustry.client.gpu.profile.GpuTimingObserver.sample("world.effect."+pass.id(),sourceFrame,-1,(System.nanoTime()-cpuBegan)/1e6,Double.NaN);}
    }
    private static void bindShadowTransmission(WorldEffectProgram shader,boolean iterationRp,PackCapabilities.WorldPath path){
        int opaque=IrisShadowTextures.getOpaqueDepthTextureId();
        if(!GL11.glIsTexture(opaque))return;
        boolean stained=iterationRp?ActivePackOptions.isEnabled(PackOptionBindings.VFOG_STAINED)
                :path==PackCapabilities.WorldPath.TRANSLUCENT&&ActivePackOptions.isEnabled(PackOptionBindings.TRANSLUCENT_COLORED_SHADOWS);
        if(iterationRp){
            bind(shader,"ShadowMap1",4,opaque);
            setInt(shader,"ShadowMap1Bound",1);
            setInt(shader,"ColoredShadows",3); // Native volume uses opaque shadow depth when stained fog is off.
        }
        if(stained&&IrisShadowTextures.getShadowTargets() instanceof net.irisshaders.iris.shadows.ShadowRenderTargets targets){
            var color=targets.getOrCreate(0);
            int texture=targets.isFlipped(0)?color.getAltTexture():color.getMainTexture();
            if(!GL11.glIsTexture(texture))return;
            bind(shader,"ShadowMap1",4,opaque);
            bind(shader,"ShadowColor0",5,texture);
            setInt(shader,"ShadowMap1Bound",1);
            setInt(shader,"ColoredShadows",iterationRp?2:1);
        }
    }

    private static com.iridium126.createmanaindustry.client.xessfg.XessFgCoordinates linearRaster(int width,int height){
        var session=ShaderPackSession.current();
        return session.xessFgPack()==null||session.options()==null?null:com.iridium126.createmanaindustry.client.dlss.DlssRuntime.irisCoordinates(session.xessFgPack().coordinates(
                new com.iridium126.createmanaindustry.client.xessfg.XessFgIrisOptions(session.options()),
                net.irisshaders.iris.uniforms.SystemTimeUniforms.COUNTER.getAsInt(),width,height,0,false,0));
    }
    private static org.joml.Matrix4f iterationRpShadowView() {
        if(Minecraft.getInstance().level.dimension()==net.minecraft.world.level.Level.END)
            return new org.joml.Matrix4f(
                    .4523250774f,.2486168185f,.85649968f,0,
                    -.8087002661f,.5192604694f,.2763556486f,0,
                    -.3760397683f,-.8176541093f,.4359310193f,0,
                    0,0,0,1);
        var source=net.irisshaders.iris.shadows.ShadowRenderer.MODELVIEW;
        float roll=(float)(1.107148718-Math.atan2(source.m11(),source.m10()));
        float yaw=(float)Math.toRadians(ActivePackOptions.doubleValue(PackOptionBindings.SUNRISE_ROTATION));
        // Same order and XY normalization as the pack's shadowModelView0/1/2 expressions.
        return new org.joml.Matrix4f().scaling(.7071067812f,.7071067812f,1)
                .rotateZ(roll).mul(source).rotateY(yaw);
    }
    private static boolean unavailable(String reason){failure=reason;return false;}
    public static String failure(){return failure;}
    private static void setInt(WorldEffectProgram shader,String name,int value){var u=shader.getUniform(name);if(u!=null)u.setInt(value);}
    private static int sampler(boolean color){int id=color?colorSampler:rawSampler;if(id==0){id=GL33.glGenSamplers();GL33.glSamplerParameteri(id,GL11.GL_TEXTURE_MIN_FILTER,color?GL11.GL_LINEAR:GL11.GL_NEAREST);GL33.glSamplerParameteri(id,GL11.GL_TEXTURE_MAG_FILTER,color?GL11.GL_LINEAR:GL11.GL_NEAREST);GL33.glSamplerParameteri(id,GL11.GL_TEXTURE_WRAP_S,GL12.GL_CLAMP_TO_EDGE);GL33.glSamplerParameteri(id,GL11.GL_TEXTURE_WRAP_T,GL12.GL_CLAMP_TO_EDGE);GL33.glSamplerParameteri(id,GL14.GL_TEXTURE_COMPARE_MODE,GL11.GL_NONE);if(color)colorSampler=id;else rawSampler=id;}return id;}
    private static void bind(WorldEffectProgram shader,String name,int unit,int texture){
        GpuUniforms.sampler(shader.id(),name,unit);
        // Zero is used only by disabled inputs. Avoid clearing unrelated targets on the unit.
        if(texture==0)return;
        GL45.glBindTextureUnit(unit,texture);
        GL33.glBindSampler(unit,sampler(unit==0));
    }

    private static void scissor(ScreenEffectBounds.Rect region) {
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(region.x0(),region.y0(),region.width(),region.height());
    }

    private static void drawMistHalf(WorldEffectProgram shader,int target,int w,int h,
            ScreenEffectBounds.Rect region,boolean linear,boolean profile,long frame) {
        int halfWidth=(w+1)/2,halfHeight=(h+1)/2;
        var halfRegion=new ScreenEffectBounds.Rect(region.x0()/2,region.y0()/2,(region.x1()+1)/2,(region.y1()+1)/2)
                .pad(2,halfWidth,halfHeight);
        mistTargets.bindHalf(w,h);
        scissor(halfRegion);
        GL30.glDisablei(GL11.GL_BLEND,0);
        GL30.glDisablei(GL11.GL_BLEND,1);
        GL30.glColorMaski(1,true,true,true,true);
        setInt(shader,"CmiMistPass",1);
        try {
            if(profile)timedMistDraw("mist.integrate",frame);
            else screenTriangle();
        } finally {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,target);
        }
        scissor(region);
        if(linear)GL30.glEnablei(GL11.GL_BLEND,0);
        bind(shader,"CmiMistHalfVolume",8,mistTargets.volume());
        bind(shader,"CmiMistHalfDepth",9,mistTargets.depth());
        setInt(shader,"CmiMistPass",2);
    }

    private static void timedMistDraw(String stage,long frame) {
        var timer=timers.computeIfAbsent(stage,id->new GpuTimestampRing(4,null,
                (f,g,ms)->GpuTimingObserver.sample("world.effect."+id,f,g,Double.NaN,ms)));
        boolean sampled=timer.begin(true,frame,-1);
        boolean completed=false;
        try {
            screenTriangle();
            completed=true;
        } finally {
            if(sampled)timer.end(completed);
        }
    }

    private static void drawImpactBloom(WorldEffectProgram bloom,int width,int height,ScreenEffectBounds.Rect region) {
        int volume=com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeImpactRuntime.INSTANCE.irisVolume();
        if(volume==0)return;
        scissor(region.pad((int)Math.ceil(height*35f/1080)+2,width,height));
        com.iridium126.createmanaindustry.client.gpu.state.GpuBindings.program(bloom.id());
        bind(bloom,"CmiVolume",0,volume);
        bloom.getUniform("CmiBloomAspect").setFloat((float)height/width);
        GL40.glBlendFuncSeparatei(0,GL11.GL_ONE_MINUS_DST_COLOR,GL11.GL_ONE,GL11.GL_ZERO,GL11.GL_ONE);
        screenTriangle();
    }
    public static double gpuMs(String id){var timer=timers.get(id);return timer==null?0:timer.lastMs();}
    public static boolean gpuSampled(String id){var timer=timers.get(id);return timer!=null&&timer.sampled();}
    public static void close(){
        sceneCopy.close();
        mistTargets.close();
        MistOcclusion.close();
        programs.values().forEach(WorldEffectProgram::close);
        programs.clear();
        if(vao!=0)GL30.glDeleteVertexArrays(vao);
        if(framebuffer!=0)GL30.glDeleteFramebuffers(framebuffer);
        vao=framebuffer=framebufferColor=0;if(colorSampler!=0)GL33.glDeleteSamplers(colorSampler);if(rawSampler!=0)GL33.glDeleteSamplers(rawSampler);colorSampler=rawSampler=0;timers.values().forEach(GpuTimestampRing::close);timers.clear();}
}
