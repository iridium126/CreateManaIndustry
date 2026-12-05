package com.iridium126.createmanaindustry.client.allaystorm.rift;

import com.iridium126.createmanaindustry.infrastructure.config.*;
import com.iridium126.createmanaindustry.client.allaystorm.visual.StormCenterView;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.Vector4f;
import org.lwjgl.opengl.*;
import java.util.Map;

/** Main-frame visibility. Never reuses a historical occlusion result. */
public final class RiftVisibility {
    private static boolean visible=true,clipping;private static RiftCulling mode=RiftCulling.NONE;
    private static int flag,fbo,query,depthSampler;
    private static boolean conditional;
    private static RiftRenderFrame projected;
    private static float[] rectangle;private static String reason="not evaluated";
    private static RiftRenderFrame owner;
    private static String identity="none";
    private RiftVisibility(){}
    public static boolean clipping(){return clipping;}
    public static int texture(){return flag;}
    public static boolean guarded(){return flag!=0&&owner==RiftRenderFrame.current()&&!RiftRenderFrame.auxiliary();}
    public static boolean visible(){return visible;}
    public static void scissor(int width,int height){if(!clipping||rectangle==null||!visible)return;GL11.glEnable(GL11.GL_SCISSOR_TEST);if(rectangle[0]>rectangle[2]){GL11.glScissor(0,0,0,0);return;}int x=Math.max(0,(int)Math.floor((rectangle[0]+1)*.5*width)-2),y=Math.max(0,(int)Math.floor((rectangle[1]+1)*.5*height)-2);int right=Math.min(width,(int)Math.ceil((rectangle[2]+1)*.5*width)+2),top=Math.min(height,(int)Math.ceil((rectangle[3]+1)*.5*height)+2);GL11.glScissor(x,y,right-x,top-y);}
    public static Map<String,Object> metadata(){
        var data=new java.util.LinkedHashMap<String,Object>();
        data.put("clipping_requested",ClientConfig.riftSkyClipping);data.put("culling_requested",ClientConfig.riftCulling.name());
        data.put("clipping_applied",clipping);data.put("culling_applied",mode.name());
        data.put("frustum_visible",visible);data.put("depth_path",reason);data.put("gpu_occlusion_result","unknown on CPU; same-frame GPU only");
        data.put("rift_identity",identity);data.put("frame",owner==null?-1:owner.number());data.put("pipeline_generation",owner==null?-1:owner.generation());
        data.put("width",owner==null?-1:owner.width());data.put("height",owner==null?-1:owner.height());return data;
    }
    public static void begin(RiftRenderFrame frame){
        try(var timing=com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages.begin("rift.visibility.prepare")){evaluate(frame);}
    }
    private static void evaluate(RiftRenderFrame frame){
        owner=frame;projected=null;identity="none";clipping=ClientConfig.riftSkyClipping;mode=ClientConfig.riftCulling;rectangle=null;visible=true;reason=mode==RiftCulling.NONE?"disabled":"frustum only";
        var mc=Minecraft.getInstance();var snapshot=AllaySkyProvider.rift();var shape=JuliaProjection.shape();
        if(snapshot==null||shape==null||mc.level==null){owner=null;reason="no active Julia bounds";return;}
        identity=snapshot.identity().toString();
        var r=AllaySkyProvider.rift(frame.camera(),frame.partial());
        var centre=StormCenterView.timeline().sample(mc.level.getGameTime(),frame.partial());if(r.w<0||centre==null){owner=null;reason="no active rift centre";return;}
        double scale=shape.scale(centre.radius(),centre.y(),snapshot.planeY(),r.w);
        var style=JuliaShape.projection(new Vector3d(r.x,r.y,r.z).length());
        rectangle=juliaBounds(new Matrix4f(frame.projection()).mul(frame.view()),shape,r.x,r.y,r.z,(float)scale,style);
        if(mode!=RiftCulling.NONE&&rectangle!=null&&rectangle[0]>rectangle[2])visible=false;
        resetFlag(visible?1:0);
    }
    /** Affine image of the original axial box, using the exact vertex shader deformation. */
    public static float[] juliaBounds(Matrix4fc viewProjection,JuliaShape shape,float x,float y,float z,float scale,JuliaShape.ProjectionStyle style){
        double length=Math.sqrt((double)x*x+(double)y*y+(double)z*z);
        float rx=(float)(x/Math.max(length,.0001)),ry=(float)(y/Math.max(length,.0001)),rz=(float)(z/Math.max(length,.0001));
        float a=style.weak(),g=scale*style.gain();
        var affine=new Matrix4f().m00(g*(1-a*rx*rx)).m01(-g*a*rx*ry).m02(-g*a*rx*rz)
                .m10(-g*a*ry*rx).m11(g*(1-a*ry*ry)).m12(-g*a*ry*rz)
                .m20(-g*a*rz*rx).m21(-g*a*rz*ry).m22(g*(1-a*rz*rz)).m30(x).m31(y).m32(z);
        affine.scale((float)(shape.xHalfExtent*1.001+.001),(float)(shape.radialHalfExtent*1.001+.001),(float)(shape.radialHalfExtent*1.001+.001));
        return bounds(new Matrix4f(viewProjection).mul(affine),0,0,0,1);
    }
    /** Bounds match Julia's far-plane clamp. Null means near crossing/uncertain: keep visible. */
    public static float[] bounds(Matrix4fc matrix,float x,float y,float z,float extent){
        if(!Float.isFinite(extent)||extent<=0)return null;
        float left=Float.POSITIVE_INFINITY,bottom=left,right=-left,top=-left,depth=1;
        for(int i=0;i<8;i++){
            var p=new Vector4f(x+((i&1)==0?-extent:extent),y+((i&2)==0?-extent:extent),z+((i&4)==0?-extent:extent),1).mul(matrix);
            if(!Float.isFinite(p.x)||!Float.isFinite(p.y)||!Float.isFinite(p.z)||!Float.isFinite(p.w)||p.w<=0||p.z<=-p.w)return null;
            left=Math.min(left,p.x/p.w);right=Math.max(right,p.x/p.w);bottom=Math.min(bottom,p.y/p.w);top=Math.max(top,p.y/p.w);
            depth=Math.min(depth,Math.min(p.z/p.w,.99999f)*.5f+.5f);
        }
        if(right< -1||left>1||top< -1||bottom>1)return new float[]{1,1,-1,-1,0};
        return new float[]{Math.max(-1,left),Math.max(-1,bottom),Math.min(1,right),Math.min(1,top),Math.max(0,Math.nextDown(depth)-.00001f)};
    }
    private static void resetFlag(float value){
        int oldDraw=GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor=GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        var colors=org.lwjgl.BufferUtils.createByteBuffer(4);GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK,colors);
        try{
            GL11.glDisable(GL11.GL_SCISSOR_TEST);GL30.glColorMaski(0,true,true,true,true);
            if(flag==0)try(var textures=new com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState(0)){
            com.iridium126.createmanaindustry.client.gpu.state.GpuTexture2DState.activate(0);
                flag=GL11.glGenTextures();GL11.glBindTexture(GL11.GL_TEXTURE_2D,flag);GL11.glTexImage2D(GL11.GL_TEXTURE_2D,0,GL30.GL_R32F,1,1,0,GL11.GL_RED,GL11.GL_FLOAT,(java.nio.ByteBuffer)null);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MIN_FILTER,GL11.GL_NEAREST);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MAG_FILTER,GL11.GL_NEAREST);fbo=GL30.glGenFramebuffers();
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL11.GL_TEXTURE_2D,flag,0);GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            }
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{value,0,0,0});
        }finally{GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,oldDraw);GL30.glColorMaski(0,colors.get(0)!=0,colors.get(1)!=0,colors.get(2)!=0,colors.get(3)!=0);enable(GL11.GL_SCISSOR_TEST,scissor);}
    }
    static boolean prepareProjection(int shader, org.joml.Matrix4fc projection, int width, int height) {
        var inputs = com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs.INSTANCE;
        var depth = inputs.opaque();
        var far = inputs.far();
        boolean useFar = far != null && far.width() == width && far.height() == height
                && far.projection().isFinite() && far.projection().m23() < 0 && far.projection().m33() == 0;
        boolean usable = mode == RiftCulling.FRUSTUM_DEPTH && visible && owner != null && depth != null
                && depth.width() == width && depth.height() == height && GL.getCapabilities().OpenGL45
                && projection.isFinite() && projection.m23() < 0 && projection.m33() == 0
                && (far == null || !far.inSceneDepth() || useFar);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setIntUniform(shader, "CullOpaque", usable ? 1 : 0);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setIntUniform(shader, "OpaqueDepth", 1);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setIntUniform(shader, "FarDepth", 2);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setIntUniform(shader, "FarBlitDepth", 3);
        if (!usable) return false;
        if (depthSampler == 0) {
            depthSampler = GL45.glCreateSamplers();
            GL33.glSamplerParameteri(depthSampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL33.glSamplerParameteri(depthSampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL33.glSamplerParameteri(depthSampler, GL14.GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
        }
        GL45.glBindTextureUnit(1, depth.texture());
        GL33.glBindSampler(1, depthSampler);
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setMat4Uniform(shader, "NearInverse",
                new Matrix4f(projection).invert());
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setIntUniform(shader, "CullFar",
                useFar ? (far.zeroToOne() ? 2 : 1) | (far.inSceneDepth() ? 4 : 0) : 0);
        if (useFar) {
            GL45.glBindTextureUnit(2, far.opaque());
            GL33.glBindSampler(2, depthSampler);
            com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setMat4Uniform(shader, "FarInverse",
                    new Matrix4f(far.projection()).invert());
            if (far.inSceneDepth()) {
                GL45.glBindTextureUnit(3, far.translucent());
                GL33.glBindSampler(3, depthSampler);
            }
        }
        GL42.glMemoryBarrier(GL42.GL_FRAMEBUFFER_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        return true;
    }

    static void raster(Runnable draw, boolean depthQualified) {
        if (!depthQualified || GL15.glGetQueryi(GL33.GL_ANY_SAMPLES_PASSED, GL15.GL_CURRENT_QUERY) != 0
                || GL15.glGetQueryi(GL15.GL_SAMPLES_PASSED, GL15.GL_CURRENT_QUERY) != 0) {
            draw.run();
            return;
        }
        if (query == 0) query = GL15.glGenQueries();
        GL15.glBeginQuery(GL33.GL_ANY_SAMPLES_PASSED, query);
        try {
            draw.run();
            projected = owner;
        } finally {
            GL15.glEndQuery(GL33.GL_ANY_SAMPLES_PASSED);
        }
    }

    /** A ready same-frame query may elide target setup as well as GPU work. */
    public static boolean fullyOccluded() {
        if (owner == null || projected != owner
                || GL15.glGetQueryObjecti(query, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) return false;
        if (GL15.glGetQueryObjecti(query, GL15.GL_QUERY_RESULT) != 0) return false;
        reason = "target omitted by same-frame Julia coverage";
        return true;
    }

    public static AutoCloseable depth(boolean qualified, int expectedDepth) {
        if (qualified && expectedDepth > 0 && owner != null && projected == owner) {
            GL30.glBeginConditionalRender(query, GL30.GL_QUERY_NO_WAIT);
            conditional = true;
            reason = "same-frame Julia silhouette, non-blocking GPU predicate";
            return () -> {
                GL30.glEndConditionalRender();
                conditional = false;
            };
        }
        reason = "frustum and available silhouette depth";
        return () -> {};
    }

    public static AutoCloseable depth(boolean qualified) { return depth(qualified, 0); }
    public static boolean conditional(){return conditional;}
    private static void enable(int cap,boolean value){if(value)GL11.glEnable(cap);else GL11.glDisable(cap);}

    public static void close() {
        if (conditional) GL30.glEndConditionalRender();
        conditional = false;
        projected = owner = null;
        if (query != 0) GL15.glDeleteQueries(query);
        if (depthSampler != 0) GL33.glDeleteSamplers(depthSampler);
        if (flag != 0) GL11.glDeleteTextures(flag);
        if (fbo != 0) GL30.glDeleteFramebuffers(fbo);
        flag = fbo = query = depthSampler = 0;
    }
}
