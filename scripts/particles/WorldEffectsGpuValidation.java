import java.nio.*;
import java.nio.charset.StandardCharsets;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import org.joml.Matrix4f;
import com.mojang.blaze3d.systems.RenderSystem;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.render.shaderpack.*;

/** Production fragments and scene-copy math on the real driver; does not claim to apply Iris mixins. */
public final class WorldEffectsGpuValidation {
    static int checks;
    static void check(boolean b,String reason){checks++;if(!b)throw new AssertionError(reason);}
    static String resource(String name)throws Exception{try(var stream=WorldEffectsGpuValidation.class.getClassLoader().getResourceAsStream(name)){if(stream==null)throw new IllegalStateException(name);return new String(stream.readAllBytes(),StandardCharsets.UTF_8);}}
    static String fragment(String name)throws Exception{
        String root="assets/createmanaindustry/shaders/worldeffects/";
        return resource(root+name+".fsh").replace("#pragma cmi_include world_effect_space.glsl",resource(root+"world_effect_space.glsl"));
    }
    static int program(String name)throws Exception{
        String vertex="#version 450 core\nout vec2 texCoord;void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);texCoord=p;gl_Position=vec4(p*2.0-1.0,0,1);}";
        return GpuShaderCompiler.graphics(name,vertex,fragment(name));
    }
    static int texture(int size,int format,float value){
        int id=GL11.glGenTextures();GL11.glBindTexture(GL11.GL_TEXTURE_2D,id);var pixels=BufferUtils.createFloatBuffer(size*size*(format==GL30.GL_R32F?1:4));
        while(pixels.hasRemaining())pixels.put(value);pixels.flip();GL11.glTexImage2D(GL11.GL_TEXTURE_2D,0,format,size,size,0,format==GL30.GL_R32F?GL11.GL_RED:GL11.GL_RGBA,GL11.GL_FLOAT,pixels);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MIN_FILTER,GL11.GL_NEAREST);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MAG_FILTER,GL11.GL_NEAREST);return id;
    }
    static void matrix(int program,String name,Matrix4f matrix){var b=BufferUtils.createFloatBuffer(16);matrix.get(b);GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program,name),false,b);}
    static void bind(int program,String name,int unit,int id){GL13.glActiveTexture(GL13.GL_TEXTURE0+unit);GL11.glBindTexture(GL11.GL_TEXTURE_2D,id);GL20.glUniform1i(GL20.glGetUniformLocation(program,name),unit);}
    static void probe(int program,int size,SceneColorCopy copy){
        int color=texture(size,GL30.GL_RGBA16F,.125f),depth=texture(size,GL30.GL_R32F,1),blocked=texture(size,GL30.GL_R32F,.001f),fbo=GL30.glGenFramebuffers(),vao=GL30.glGenVertexArrays();
        try{
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,fbo);GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL11.GL_TEXTURE_2D,color,0);
            check(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)==GL30.GL_FRAMEBUFFER_COMPLETE,"fixture framebuffer");GL11.glViewport(0,0,size,size);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);int snapshot=copy.capture(size,size);check(snapshot!=color,"read/write isolation");
            GL11.glBindTexture(GL11.GL_TEXTURE_2D,snapshot);var captured=BufferUtils.createFloatBuffer(size*size*4);GL11.glGetTexImage(GL11.GL_TEXTURE_2D,0,GL11.GL_RGBA,GL11.GL_FLOAT,captured);
            for(int i=0;i<captured.limit();i++)check(Math.abs(captured.get(i)-.125)<.001,"scene copy value");
            GL20.glUseProgram(program);GL30.glBindVertexArray(vao);GL11.glDisable(GL11.GL_DEPTH_TEST);GL11.glDisable(GL11.GL_BLEND);
            var projection=new Matrix4f().perspective((float)Math.PI/2,1,.1f,100);var view=new Matrix4f().lookAt(0,0,0,0,1,0,0,0,-1);
            matrix(program,"CmiWorldCamera.IProjMat",new Matrix4f(projection).invert());matrix(program,"CmiWorldCamera.IViewMat",new Matrix4f(view).invert());
            GL20.glUniform3f(GL20.glGetUniformLocation(program,"CmiWorldCamera.CameraPosition"),0,0,0);GL20.glUniform4f(GL20.glGetUniformLocation(program,"ProbeAnchor"),0,10,0,4);GL20.glUniform1f(GL20.glGetUniformLocation(program,"ProbeTime"),1);
            bind(program,"DiffuseSampler0",0,snapshot);
            GL20.glUniform4f(GL20.glGetUniformLocation(program,"ExposureParams"),10,37,.1f,0);
            WorldEffectProgram.setExposureRange(program,.125f,32f);
            for(int mode:new int[]{0,1,2}){
                GL20.glUniform1i(GL20.glGetUniformLocation(program,"OutputMode"),mode);
                for(boolean occluded:new boolean[]{false,true}){
                    bind(program,"DiffuseDepthSampler",1,occluded?blocked:depth);GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
                    var pixels=BufferUtils.createFloatBuffer(size*size*4);GL11.glReadPixels(0,0,size,size,GL11.GL_RGBA,GL11.GL_FLOAT,pixels);int changed=0;
                    for(int i=0;i<pixels.limit();i+=4){check(Float.isFinite(pixels.get(i)),"finite output");if(Math.abs(pixels.get(i)-.125)>.001)changed++;}
                    check(occluded?changed==0:changed>0,"probe depth/mode "+mode+" occluded="+occluded);
                }
            }
            // The anchor is directly above the camera. Its finite disk is entirely
            // outside this horizontal view; even horizon-crossing quads stay unchanged.
            bind(program,"DiffuseDepthSampler",1,depth);
            for(float tilt:new float[]{-.03f,0,.03f}){
                var horizontal=new Matrix4f().lookAt(0,0,0,0,tilt,1,0,1,0);
                matrix(program,"CmiWorldCamera.IViewMat",new Matrix4f(horizontal).invert());
                for(int mode:new int[]{0,1,2}){
                    GL20.glUniform1i(GL20.glGetUniformLocation(program,"OutputMode"),mode);GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
                    var pixels=BufferUtils.createFloatBuffer(size*size*4);GL11.glReadPixels(0,0,size,size,GL11.GL_RGBA,GL11.GL_FLOAT,pixels);
                    for(int i=0;i<pixels.limit();i++)check(Math.abs(pixels.get(i)-.125)<.001,"no horizon tint: overhead anchor tilt="+tilt+" mode="+mode);
                }
            }
            RenderSystem.colorMask(false,true,false,true);
            GL30.glEnablei(GL11.GL_BLEND,1);
            GL40.glBlendFuncSeparatei(1,GL11.GL_DST_COLOR,GL11.GL_ONE_MINUS_DST_COLOR,GL11.GL_ONE,GL11.GL_ZERO);
            GL40.glBlendEquationSeparatei(1,GL14.GL_FUNC_REVERSE_SUBTRACT,GL14.GL_FUNC_SUBTRACT);
            GL30.glColorMaski(1,true,false,false,false);
            try(var state=new WorldEffectState()){
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,0);GL11.glViewport(3,4,5,6);GL20.glUseProgram(0);GL30.glBindVertexArray(0);
                RenderSystem.colorMask(true,true,true,true);
                GL11.glDisable(GL11.GL_BLEND);RenderSystem.blendFuncSeparate(GL11.GL_ONE,GL11.GL_ZERO,GL11.GL_ONE,GL11.GL_ZERO);GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD,GL14.GL_FUNC_ADD);
            }
            check(GL30.glIsEnabledi(GL11.GL_BLEND,1),"indexed blend enable restoration");
            check(GL30.glGetIntegeri(GL14.GL_BLEND_SRC_RGB,1)==GL11.GL_DST_COLOR&&GL30.glGetIntegeri(GL14.GL_BLEND_DST_RGB,1)==GL11.GL_ONE_MINUS_DST_COLOR,"indexed RGB blend restoration");
            check(GL30.glGetIntegeri(GL14.GL_BLEND_SRC_ALPHA,1)==GL11.GL_ONE&&GL30.glGetIntegeri(GL14.GL_BLEND_DST_ALPHA,1)==GL11.GL_ZERO,"indexed alpha blend restoration");
            check(GL30.glGetIntegeri(GL20.GL_BLEND_EQUATION_RGB,1)==GL14.GL_FUNC_REVERSE_SUBTRACT&&GL30.glGetIntegeri(GL20.GL_BLEND_EQUATION_ALPHA,1)==GL14.GL_FUNC_SUBTRACT,"indexed blend equation restoration");
            var indexedMask=new int[4];GL30.glGetIntegeri_v(GL11.GL_COLOR_WRITEMASK,1,indexedMask);check(indexedMask[0]==1&&indexedMask[1]==0&&indexedMask[2]==0&&indexedMask[3]==0,"indexed color mask restoration");GL30.glDisablei(GL11.GL_BLEND,1);
            var mask=new int[4];GL11.glGetIntegerv(GL11.GL_COLOR_WRITEMASK,mask);check(mask[0]==0&&mask[1]==1&&mask[2]==0&&mask[3]==1,"color mask restoration");RenderSystem.colorMask(true,true,true,true);
            check(GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING)==fbo,"framebuffer restoration");check(GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM)==program,"program restoration");check(GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING)==vao,"VAO restoration");
        }finally{GL20.glUseProgram(0);GL30.glBindVertexArray(0);GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,0);GL30.glDeleteFramebuffers(fbo);GL30.glDeleteVertexArrays(vao);for(int id:new int[]{color,depth,blocked})GL11.glDeleteTextures(id);}
    }
    static void mistLighting(int program,SceneColorCopy copy){
        int size=32,color=texture(size,GL30.GL_RGBA16F,.125f),depth=texture(size,GL30.GL_R32F,1),fbo=GL30.glGenFramebuffers(),vao=GL30.glGenVertexArrays();
        try{
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,fbo);GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL11.GL_TEXTURE_2D,color,0);GL11.glViewport(0,0,size,size);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);int snapshot=copy.capture(size,size);
            GL20.glUseProgram(program);GL30.glBindVertexArray(vao);GL11.glDisable(GL11.GL_DEPTH_TEST);GL11.glDisable(GL11.GL_BLEND);
            matrix(program,"CmiWorldCamera.IProjMat",new Matrix4f().perspective((float)Math.PI/2,1,.1f,100).invert());
            matrix(program,"CmiWorldCamera.IViewMat",new Matrix4f().lookAt(0,0,0,0,1,0,0,0,-1).invert());
            GL20.glUniform3f(GL20.glGetUniformLocation(program,"CmiWorldCamera.CameraPosition"),0,0,0);
            bind(program,"DiffuseSampler0",0,snapshot);bind(program,"DiffuseDepthSampler",1,depth);
            bind(program,"CmiMistTiles",6,0);
            // The unobstructed fixture has no atlas. Keep its sampler types on the
            // same distinct units as the renderer, including on the half-size pass.
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"CmiMistBlockers"),10);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"CmiMistFineDepth"),11);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"CmiMistField"),12);
            GL20.glUniform4f(GL20.glGetUniformLocation(program,"CmiMistOcclusion[0]"),-2,0,0,0);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"AtomizerCount"),1);GL20.glUniform1i(GL20.glGetUniformLocation(program,"PaletteCount"),1);
            GL20.glUniform1fv(GL20.glGetUniformLocation(program,"AtomizerData"),new float[]{0,5,0,1f/49,0,1});
            GL20.glUniform4fv(GL20.glGetUniformLocation(program,"MistPalette"),new float[]{1,1,1,0});
            GL20.glUniform1f(GL20.glGetUniformLocation(program,"MistOpacity"),.4f);GL20.glUniform1f(GL20.glGetUniformLocation(program,"MistDensity"),.25f);GL20.glUniform1f(GL20.glGetUniformLocation(program,"MistStepScale"),.8f);
            double[] energy=new double[2];int sample=0;
            for(float sunY:new float[]{-1,1}){
                GL20.glUniform3f(GL20.glGetUniformLocation(program,"SunDirection"),0,sunY,0);GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
                var pixels=BufferUtils.createFloatBuffer(size*size*4);GL11.glReadPixels(0,0,size,size,GL11.GL_RGBA,GL11.GL_FLOAT,pixels);
                for(int i=0;i<pixels.limit();i+=4){check(Float.isFinite(pixels.get(i)),"finite mist lighting");energy[sample]+=pixels.get(i);}
                sample++;
            }
            check(energy[1]>energy[0]*1.05,"daytime scattering must respond to the uploaded sun direction");
            mistShadowTransmission(program,size,copy);
            // Sample a central region where the field is smooth, under different integration step lengths.
            GL20.glUniform3f(GL20.glGetUniformLocation(program,"SunDirection"),0,1,0);
            GL20.glUniform1f(GL20.glGetUniformLocation(program,"MistStepScale"),.5f);
            float[] fine = mistImage(program,size,copy,0,1), fineWhite = mistImage(program,size,copy,1,1);
            GL20.glUniform1f(GL20.glGetUniformLocation(program,"MistStepScale"),1.15f);
            float[] coarse = mistImage(program,size,copy,0,1), coarseWhite = mistImage(program,size,copy,1,1);
            double fineLight=0,coarseLight=0,fineTransmission=0,coarseTransmission=0;
            for(int y=13;y<19;y++)for(int x=13;x<19;x++){
                int pixel=(y*size+x)*4;
                fineLight+=fine[pixel];coarseLight+=coarse[pixel];
                fineTransmission+=fineWhite[pixel]-fine[pixel];coarseTransmission+=coarseWhite[pixel]-coarse[pixel];
            }
            check(Math.abs(fineLight-coarseLight)/fineLight<.05,"mist radiance converges when changing step size");
            check(Math.abs(fineTransmission-coarseTransmission)/fineTransmission<.05,"mist absorption converges when changing step size");
            GL20.glUniform1f(GL20.glGetUniformLocation(program,"MistStepScale"),.8f);
            GL20.glUniform3f(GL20.glGetUniformLocation(program,"SunDirection"),0,1,0);
            float[] radiance=mistImage(program,size,copy,0,1),white=mistImage(program,size,copy,1,1);
            for(float gamma:new float[]{1,2,2.2f})for(float background:new float[]{0,.02f,.18f,.5f,.9f}){
                var pixels=mistImage(program,size,copy,background,gamma);
                double stored=Float.float16ToFloat(Float.floatToFloat16(background));
                for(int i=0;i<pixels.length;i+=4)for(int channel=0;channel<3;channel++){
                    double fog=radiance[i+channel],transmittance=Math.max(0,Math.min(1,white[i+channel]-fog));
                    double expected=Math.pow(Math.pow(stored,gamma)*transmittance+fog,1.0/gamma);
                    check(Math.abs(pixels[i+channel]-expected)<.004,"native scene transfer gamma="+gamma+" background="+background);
                }
            }
            GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{.2f,.2f,.2f,.75f});
            bind(program,"DiffuseSampler0",0,0);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"MistTargetMode"),4);
            GL20.glUniform1f(GL20.glGetUniformLocation(program,"CmiRadianceScale"),.125f);
            GL11.glEnable(GL11.GL_BLEND);
            GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD,GL14.GL_FUNC_ADD);
            GL14.glBlendFuncSeparate(GL11.GL_ONE,GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ZERO,GL11.GL_ONE);
            GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
            float[] blended=new float[size*size*4];
            GL11.glReadPixels(0,0,size,size,GL11.GL_RGBA,GL11.GL_FLOAT,blended);
            for(int i=0;i<blended.length;i+=4){
                for(int channel=0;channel<3;channel++){
                    float fog=radiance[i+channel];
                    float trans=Math.clamp(white[i+channel]-fog,0,1);
                    check(Math.abs(blended[i+channel]-(.2f*trans+fog*.125f))<.001,
                            "IterationRP blends linear radiance without sampling the destination");
                }
                check(blended[i+3]==.75f,"IterationRP preserves packed scene alpha");
            }
            GL11.glDisable(GL11.GL_BLEND);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"MistTargetMode"),0);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"AtomizerCount"),0);
            var empty=mistImage(program,size,copy,.18f,2.2f);
            for(float value:empty)check(Math.abs(value-.18)<.001,"empty encoded native scene stays untouched");
        }finally{GL20.glUseProgram(0);GL30.glBindVertexArray(0);GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,0);GL30.glDeleteFramebuffers(fbo);GL30.glDeleteVertexArrays(vao);GL11.glDeleteTextures(color);GL11.glDeleteTextures(depth);}
    }
    static void mistShadowTransmission(int program,int size,SceneColorCopy copy){
        int blocked=texture(8,GL30.GL_R32F,.2f),lit=texture(8,GL30.GL_R32F,.85f);
        int stained=texture(8,GL30.GL_RGBA16F,0);
        GL44.glClearTexImage(stained,0,GL11.GL_RGBA,GL11.GL_FLOAT,new float[]{.9f,.32f,.08f,.5f});
        try{
            GL20.glUniform3f(GL20.glGetUniformLocation(program,"SunDirection"),0,1,0);
            matrix(program,"ShadowModelView",new Matrix4f());
            matrix(program,"ShadowProjection",new Matrix4f().scaling(.08f));
            GL20.glUniform1f(GL20.glGetUniformLocation(program,"ShadowMapResolution"),8);
            GL20.glUniform1f(GL20.glGetUniformLocation(program,"ShadowDepthScale"),1);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"ShadowMapBound"),1);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"ShadowMap1Bound"),1);
            bind(program,"ShadowMap0",2,blocked);
            bind(program,"ShadowMap1",4,blocked);
            bind(program,"ShadowColor0",5,stained);
            GL20.glUniform1i(GL20.glGetUniformLocation(program,"ColoredShadows"),2);
            int center=(size/2*size+size/2)*4;
            var dark=mistImage(program,size,copy,0,1);
            bind(program,"ShadowMap1",4,lit);
            var tinted=mistImage(program,size,copy,0,1);
            bind(program,"ShadowMap0",2,lit);
            var sun=mistImage(program,size,copy,0,1);
            check(sun[center]>dark[center]*1.15,"opaque geometry occludes direct volume light");
            check(tinted[center]>dark[center]+.01f,"translucent RTWSM tint transmits red light");
            check(tinted[center+2]-dark[center+2]<(tinted[center]-dark[center])*.15f,"stained blue channel attenuates independently");
        }finally{
            for(int id:new int[]{blocked,lit,stained})GL11.glDeleteTextures(id);
            for(String name:new String[]{"ShadowMapBound","ShadowMap1Bound","ColoredShadows"})
                GL20.glUniform1i(GL20.glGetUniformLocation(program,name),0);
        }
    }
    static void halfMistKeepsSceneRaster(int program, int size, boolean iris) throws Exception {
        var targetsClass = Class.forName("com.iridium126.createmanaindustry.client.render.shaderpack.MistRenderTargets");
        var constructor = targetsClass.getDeclaredConstructor();
        var bindHalf = targetsClass.getDeclaredMethod("bindHalf", int.class, int.class);
        var volume = targetsClass.getDeclaredMethod("volume");
        var halfDepth = targetsClass.getDeclaredMethod("depth");
        for (var member : new java.lang.reflect.AccessibleObject[]{constructor, bindHalf, volume, halfDepth})
            member.setAccessible(true);
        int color = texture(size, GL30.GL_RGBA16F, 0), scene = texture(size, GL30.GL_RGBA16F, 0),
                depth = texture(size, GL30.GL_R32F, 1), framebuffer = GL30.glGenFramebuffers();
        int vao = GL30.glGenVertexArrays(), buffer = GL45.glCreateBuffers(), tiles = GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
        int tileCount = ((size + 15) / 16) * ((size + 15) / 16);
        int[] masks = new int[tileCount];
        java.util.Arrays.fill(masks, 1);
        GL45.glNamedBufferData(buffer, masks, GL15.GL_STATIC_DRAW);
        GL45.glTextureBuffer(tiles, GL30.GL_R32UI, buffer);
        try (var targets = (AutoCloseable) constructor.newInstance()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, color, 0);
            RenderSystem.viewport(0, 0, size, size);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(5, 7, 9, 11);
            try (var state = new WorldEffectState(true, 13, true, true)) {
                GL20.glUseProgram(program);
                GL30.glBindVertexArray(vao);
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDisable(GL11.GL_BLEND);
                matrix(program,"CmiWorldCamera.IProjMat",new Matrix4f().perspective((float)Math.PI/2,1,.1f,100).invert());
                matrix(program,"CmiWorldCamera.IViewMat",new Matrix4f().lookAt(0,0,0,0,1,0,0,0,-1).invert());
                bind(program, "DiffuseDepthSampler", 1, depth);
                bind(program, "DiffuseSampler0", 0, scene);
                GL45.glBindTextureUnit(6, tiles);
                GL20.glUniform1i(GL20.glGetUniformLocation(program,"CmiMistTiles"),6);
                GL20.glUniform1i(GL20.glGetUniformLocation(program,"AtomizerCount"),1);
                GL20.glUniform1i(GL20.glGetUniformLocation(program,"PaletteCount"),1);
                GL20.glUniform1fv(GL20.glGetUniformLocation(program,"AtomizerData"),new float[]{0,3,0,1f/49,0,1});
                GL20.glUniform4fv(GL20.glGetUniformLocation(program,"MistPalette"),new float[]{1,0.75f,0.5f,1});
                GL20.glUniform2i(GL20.glGetUniformLocation(program, "CmiMistExtent"), size, size);
                int pass = GL20.glGetUniformLocation(program, "CmiMistPass");
                GL20.glUniform1i(GL20.glGetUniformLocation(program, "MistTargetMode"), iris ? 4 : 0);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "CmiRadianceScale"), 1);
                GL20.glUniform1f(GL20.glGetUniformLocation(program, "CmiSceneGamma"), 1);
                bindHalf.invoke(targets, size, size);
                int[] viewport = new int[4];
                GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
                check(java.util.Arrays.equals(viewport, new int[]{0, 0, size, size}), "half integration keeps scene viewport");
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
                GL11.glScissor(0, 0, (size + 1) / 2, (size + 1) / 2);
                GL20.glUniform1i(pass, 1);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
                GL11.glScissor(0, 0, size, size);
                bind(program, "CmiMistHalfVolume", 8, (int) volume.invoke(targets));
                bind(program, "CmiMistHalfDepth", 9, (int) halfDepth.invoke(targets));
                GL20.glUniform1i(pass, 2);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
                float[] pixels = new float[size * size * 4];
                GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
                for (int y : new int[]{size / 4, size * 3 / 4}) for (int x : new int[]{size / 4, size * 3 / 4})
                    check(pixels[(y * size + x) * 4] > 0.001f, "resolved fog covers quadrant " + x + "/" + y);
            }
            int[] viewport = new int[4], scissor = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, scissor);
            check(java.util.Arrays.equals(viewport, new int[]{0, 0, size, size}), "next draw receives full scene viewport");
            check(!GL11.glIsEnabled(GL11.GL_SCISSOR_TEST) && java.util.Arrays.equals(scissor,new int[]{5,7,9,11}),
                    "next draw receives caller scissor");
            check(GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING) == framebuffer
                    && GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING) == framebuffer, "next draw receives scene framebuffer");
        } finally {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            GL30.glDeleteFramebuffers(framebuffer);
            GL30.glDeleteVertexArrays(vao);
            GL15.glDeleteBuffers(buffer);
            for (int texture : new int[]{color, scene, depth, tiles}) GL11.glDeleteTextures(texture);
        }
    }
    static float[] mistImage(int program,int size,SceneColorCopy copy,float background,float gamma){
        GL30.glClearBufferfv(GL11.GL_COLOR,0,new float[]{background,background,background,background});
        GL13.glActiveTexture(GL13.GL_TEXTURE0);int scene=copy.capture(size,size);bind(program,"DiffuseSampler0",0,scene);
        GL20.glUniform1f(GL20.glGetUniformLocation(program,"CmiSceneGamma"),gamma);GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
        var pixels=BufferUtils.createFloatBuffer(size*size*4);GL11.glReadPixels(0,0,size,size,GL11.GL_RGBA,GL11.GL_FLOAT,pixels);float[] result=new float[pixels.limit()];pixels.get(result);return result;
    }
    static void exposureRange(int program, String name) {
        WorldEffectProgram.setExposureRange(program,.25f,16f);
        int location = GL20.glGetUniformLocation(program,"ExposureRange");
        if (!name.equals("geode_impact_bloom")) {
            check(location >= 0, name+" missing ExposureRange");
            float[] values = new float[2];
            GL20.glGetUniformfv(program, location, values);
            check(values[0]==.25f && values[1]==16f, name+" ExposureRange upload");
        }
        check(GL11.glGetError()==GL11.GL_NO_ERROR, name+" ExposureRange GL error");
    }
    public static void main(String[] args)throws Exception{
        long window=GpuValidationSupport.open("CMI world effects validation");check(window!=0,"OpenGL context");
        try{
            RenderSystem.initRenderThread();System.out.println(GL11.glGetString(GL11.GL_RENDERER));
            for(String name:new String[]{"mist_volumetric_iris","storm_visual_probe","geode_impact_iris","geode_impact_bloom"}){int p=program(name);try{check(p!=0,"production fragment "+name);exposureRange(p,name);try(var copy=new SceneColorCopy()){if(name.equals("storm_visual_probe")){probe(p,32,copy);probe(p,64,copy);}if(name.equals("mist_volumetric_iris")){mistLighting(p,copy);for(int size:new int[]{32,35}) for(boolean iris:new boolean[]{false,true}) halfMistKeepsSceneRaster(p,size,iris);}}}finally{com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.clearUniformProgram(p);GL20.glDeleteProgram(p);}}
            check(GL11.glGetError()==GL11.GL_NO_ERROR,"GL errors");System.out.println("World effects GPU: "+checks+" assertions passed");
        }finally{GpuValidationSupport.close(window);}
    }
}
