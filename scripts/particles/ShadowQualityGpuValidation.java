import java.nio.*;
import java.nio.file.*;
import java.util.*;
import org.lwjgl.opengl.*;
import org.lwjgl.glfw.*;
import com.iridium126.createmanaindustry.client.particles.engine.*;

/** Isolated shadow-pass state measurements. These do not qualify a full draw. */
public class ShadowQualityGpuValidation extends ModelShadowGpuValidation {
    static final Path OUT=Path.of(System.getProperty("cmi.benchmark.output","build/shadow-quality/results"));
    static final List<String> samples=new ArrayList<>(List.of("kind,count,scenario,round,pair,a_ms,b_ms"));
    static double timed(Runnable work){int q=GL15.glGenQueries();try{GL15.glBeginQuery(GL33.GL_TIME_ELAPSED,q);work.run();GL15.glEndQuery(GL33.GL_TIME_ELAPSED);return GL33.glGetQueryObjectui64(q,GL15.GL_QUERY_RESULT)/1e6;}finally{GL15.glDeleteQueries(q);}}
    static void pair(String kind,int n,String scene,int round,Runnable a,Runnable b){
        long deadline=System.nanoTime()+1_000_000_000L;int warm=0;
        while(warm++<64||System.nanoTime()<deadline){a.run();b.run();if((warm&15)==0)GL11.glFinish();}GL11.glFinish();
        for(int i=0;i<64;i++){double av,bv;if((i&1)==0){av=timed(a);bv=timed(b);}else{bv=timed(b);av=timed(a);}samples.add(kind+","+n+","+scene+","+round+","+i+","+av+","+bv);}
    }
    static void stateBoundaries(){
        GL20.glUseProgram(0);com.mojang.blaze3d.systems.RenderSystem.initRenderThread();
        int alignment=GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT),foreign=buffer(bytes(alignment+64));
        var outer=new com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState();
        var old=new com.iridium126.createmanaindustry.client.packages.render.PackageRenderState();
        var narrow=new com.iridium126.createmanaindustry.client.packages.render.PackageRenderState(false);
        try{for(var draw:new com.iridium126.createmanaindustry.client.packages.render.PackageRenderState[]{old,narrow}){
            GL30.glBindBufferRange(GL43.GL_SHADER_STORAGE_BUFFER,0,foreign,alignment,64);GL30.glBindBufferRange(GL43.GL_SHADER_STORAGE_BUFFER,30,foreign,alignment,64);
            com.mojang.blaze3d.systems.RenderSystem.depthMask(true);com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
            GL30.glEnablei(GL11.GL_BLEND,1);GL40.glPatchParameteri(GL40.GL_PATCH_VERTICES,3);
            outer.capture();draw.capture();GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER,0,0);GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER,30,0);
            com.mojang.blaze3d.systems.RenderSystem.depthMask(false);com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();GL30.glDisablei(GL11.GL_BLEND,1);GL40.glPatchParameteri(GL40.GL_PATCH_VERTICES,4);
            draw.restoreVanillaState();draw.restore();outer.restore();
            for(int binding:new int[]{0,30})check(GL30.glGetIntegeri(GL43.GL_SHADER_STORAGE_BUFFER_BINDING,binding)==foreign&&GL32.glGetInteger64i(GL43.GL_SHADER_STORAGE_BUFFER_START,binding)==alignment,"state range lost");
            check(GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK)&&GL11.glIsEnabled(GL11.GL_DEPTH_TEST),"depth state lost");check(GL30.glIsEnabledi(GL11.GL_BLEND,1),"indexed blend lost");check(GL11.glGetInteger(GL40.GL_PATCH_VERTICES)==3,"patch state lost");
        }
        // Frozen hook also queried these states after PackageRenderState had captured them.
        Runnable a=()->{outer.capture();old.capture();
            GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
            GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
            GL11.glIsEnabled(GL11.GL_DEPTH_TEST);GL11.glIsEnabled(GL11.GL_BLEND);GL11.glIsEnabled(GL11.GL_CULL_FACE);GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
            old.restoreVanillaState();old.restore();outer.restore();};
        Runnable b=()->{outer.capture();narrow.capture();narrow.restoreVanillaState();narrow.restore();outer.restore();};
        for(int i=0;i<64;i++){a.run();b.run();}
        for(int round=0;round<3;round++)for(int sample=0;sample<64;sample++){
            double av,bv;if((sample&1)==0){long start=System.nanoTime();for(int i=0;i<16;i++)a.run();av=(System.nanoTime()-start)/16e6;start=System.nanoTime();for(int i=0;i<16;i++)b.run();bv=(System.nanoTime()-start)/16e6;}
            else{long start=System.nanoTime();for(int i=0;i<16;i++)b.run();bv=(System.nanoTime()-start)/16e6;start=System.nanoTime();for(int i=0;i<16;i++)a.run();av=(System.nanoTime()-start)/16e6;}
            samples.add("STATE_CPU,0,boundary,"+round+","+sample+","+av+","+bv);
        }
        }finally{GL15.glDeleteBuffers(foreign);}
    }
    public static void main(String[] args)throws Exception{
        long window=GpuValidationSupport.open("Shadow quality probe");Files.createDirectories(OUT);
        try{System.out.println(GL11.glGetString(GL11.GL_RENDERER));stateBoundaries();check(GL11.glGetError()==0,"final GL error");System.out.println("Shadow state: "+checks+" assertions passed; full-draw qualification not claimed");}
        finally{Files.write(OUT.resolve("samples.csv"),samples);GpuValidationSupport.close(window);}
    }
}
