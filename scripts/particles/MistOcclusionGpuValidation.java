import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderSources;
import java.io.*;
import java.nio.file.*;
import org.joml.Matrix4f;
import static org.lwjgl.opengl.GL45.*;

/** Run with scripts/particles/gpu.init.gradle and -PparticleSuite=MistOcclusionGpuValidation. */
public final class MistOcclusionGpuValidation {
    static String source(String file) {
        String root = "shaders/worldeffects/";
        return GpuShaderSources.load(root+file,root,path -> {
            try { return Files.readString(Path.of("src/main/resources/assets/createmanaindustry",path)); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
    }

    static void attach(int program, int kind, String source) {
        int shader = glCreateShader(kind);
        glShaderSource(shader,source);
        glCompileShader(shader);
        if (glGetShaderi(shader,GL_COMPILE_STATUS)==0) throw new AssertionError(glGetShaderInfoLog(shader));
        glAttachShader(program,shader);
        glDeleteShader(shader);
    }

    static int program(String vertex, String fragment) {
        int id = glCreateProgram();
        if (vertex == null) attach(id,GL_COMPUTE_SHADER,fragment);
        else {
            attach(id,GL_VERTEX_SHADER,vertex);
            attach(id,GL_FRAGMENT_SHADER,fragment);
        }
        glLinkProgram(id);
        if (glGetProgrami(id,GL_LINK_STATUS)==0) throw new AssertionError(glGetProgramInfoLog(id));
        return id;
    }

    public static void main(String[] args) {
        long window = GpuValidationSupport.open(64,64,"Mist occlusion",true);
        try {
            String fog = source("mist_volumetric_iris.fsh");
            glDeleteProgram(program("#version 450 core\nout vec2 texCoord; void main(){texCoord=vec2(0);gl_Position=vec4(1);}",fog));
            int depth = program(source("mist_occlusion.vsh"),source("mist_occlusion.fsh"));
            int test = program(null, "#version 450 core\n"
                    + fog.substring(fog.indexOf("uniform samplerCubeArray"),fog.indexOf("uniform sampler2D CmiMistHalfVolume"))
                    + fog.substring(fog.indexOf("bool mistVisible"),fog.indexOf("struct MistMaterial"))
                    + """
                    layout(local_size_x=1) in;
                    layout(std430,binding=0) buffer Result { int visible; };
                    uniform vec3 point;
                    uniform bool integrate;
                    void main(){
                        if (integrate) visible=int(round(1200*segmentDensity(0,point,vec3(.5,0,0),.0625)));
                        else visible=mistVisible(0,point,dot(point,point))?1:0;
                    }
                    """);
            int result = glCreateBuffers();
            int field = glCreateTextures(GL_TEXTURE_3D);
            glTextureStorage3D(field,1,GL_RGBA8,264,264,132);
            glTextureParameteri(field,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
            glTextureParameteri(field,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
            glBindTextureUnit(1,field);
            glProgramUniform1i(test,glGetUniformLocation(test,"CmiMistField"),1);
            glNamedBufferData(result,4,GL_DYNAMIC_READ);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,result);
            int cube = glCreateTextures(GL_TEXTURE_CUBE_MAP_ARRAY);
            glTextureStorage3D(cube,2,GL_DEPTH_COMPONENT32F,128,128,12);
            glTextureParameteri(cube,GL_TEXTURE_MIN_FILTER,GL_NEAREST_MIPMAP_NEAREST);
            glTextureParameteri(cube,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            int fbo = glCreateFramebuffers();
            glNamedFramebufferDrawBuffer(fbo,GL_NONE);
            glNamedFramebufferReadBuffer(fbo,GL_NONE);
            glBindFramebuffer(GL_FRAMEBUFFER,fbo);
            int vao = glCreateVertexArrays(), vbo = glCreateBuffers();
            glBindVertexArray(vao);
            glNamedBufferData(vbo,new float[]{1,-2,-2,7, 1,2,-2,7, 1,2,2,7, 1,-2,2,7},GL_STATIC_DRAW);
            glVertexArrayVertexBuffer(vao,0,vbo,0,16);
            glEnableVertexArrayAttrib(vao,0);
            glVertexArrayAttribFormat(vao,0,4,GL_FLOAT,false,0);
            glEnable(GL_DEPTH_TEST);
            glBindTextureUnit(0,cube);
            for (int mip=0; mip<2; mip++) {
                int side=128>>mip;
                glViewport(0,0,side,side);
                glClearTexSubImage(cube,mip,0,0,0,side,side,6,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{1});
                glUseProgram(depth);
                glUniform1i(4,-1);
                for (int face=0; face<6; face++) {
                    glNamedFramebufferTextureLayer(fbo,GL_DEPTH_ATTACHMENT,cube,mip,face);
                    glUniform1i(5,face);
                    var m = new Matrix4f();
                    float turn=(float)Math.PI/2;
                    if (face<4) m.rotateZ(new int[]{0,2,1,-1}[face]*turn);
                    else m.rotateY(face==4 ? -turn : turn);
                    glUniformMatrix4fv(0,false,m.get(new float[16]));
                    glDrawArrays(GL_TRIANGLE_FAN,0,4);
                }
                glCopyImageSubData(cube,GL_TEXTURE_CUBE_MAP_ARRAY,mip,0,0,0,cube,GL_TEXTURE_CUBE_MAP_ARRAY,mip,0,0,6,side,side,6);
                float[] sample = new float[1];
                glGetTextureSubImage(cube,mip,side/2,side/2,6,1,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,sample);
                if (Math.abs(sample[0]*65536-1)>.001) throw new AssertionError("Wrong radial depth");
                glUseProgram(test);
                int info=glGetUniformLocation(test,"CmiMistOcclusion");
                glUniform4f(info,1,mip,0,0);
                int integrate=glGetUniformLocation(test,"integrate");
                glUniform1i(integrate,1);
                // Wall at x=1. Two, one and zero visible subsegments as the segment moves.
                segment(test,result,.75f,700);
                segment(test,result,1.25f,325);
                segment(test,result,1.75f,0);
                glUniform1i(integrate,0);
                for (int face=0; face<6; face++) {
                    float[] p={.11f,-.23f,.07f};
                    p[face/2]=face%2==0 ? 2 : -2;
                    check(test,result,p,false);
                    p[face/2]*=.25f;
                    check(test,result,p,true);
                }
                glClearTexSubImage(cube,mip,0,0,6,side,side,1,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{1});
                check(test,result,new float[]{2,0,0},true);
                glUniform4f(info,0,mip,0,0);
                check(test,result,new float[]{2,0,0},false);
                glUniform4f(info,1,mip,mip==0 ? 1 : 0,1);
                glUniform4f(glGetUniformLocation(test,"CmiMistRotation"),0,0,-.70710678f,.70710678f);
                check(test,result,new float[]{0,2,0},true);
                check(test,result,new float[]{2,0,0},false);
                glUniform4f(info,-1,0,0,0);
                check(test,result,new float[]{2,0,0},false);
                glUniform4f(info,-2,0,0,0);
                check(test,result,new float[]{2,0,0},true);

                // A half-height shutter in the open +X face. First exclude the emitter cell.
                glUseProgram(depth);
                glNamedFramebufferTextureLayer(fbo,GL_DEPTH_ATTACHMENT,cube,mip,6);
                glUniform1i(5,0);
                glUniform1i(4,7);
                glUniformMatrix4fv(0,false,new Matrix4f().translate(0,-1,0).scale(1,.5f,1).get(new float[16]));
                glDrawArrays(GL_TRIANGLE_FAN,0,4);
                glUseProgram(test);
                glUniform4f(info,1,mip,0,0);
                check(test,result,new float[]{2,-1,0},true);
                glUseProgram(depth);
                glUniform1i(4,-1);
                glDrawArrays(GL_TRIANGLE_FAN,0,4);
                glUseProgram(test);
                check(test,result,new float[]{2,-1,0},false);
                check(test,result,new float[]{2,1,0},true);
            }
            int grid=glGetUniformLocation(test,"CmiMistGrid");
            int info=glGetUniformLocation(test,"CmiMistOcclusion");
            glUniform1i(glGetUniformLocation(test,"integrate"),1);
            glUniform4f(info,-2,0,0,0);
            glUniform4f(grid,17,2,2,0);
            fill(field,0,0,0,0);
            segment(test,result,2,0);
            fill(field,255,0,255,128);
            glUniform4f(grid,17,2,0,0);
            segment(test,result,2,0);
            glUniform4f(grid,17,2,2,0);
            segment(test,result,2,600);
            glUniform4f(info,0,0,0,0);
            segment(test,result,2,0);
            fill(field,255,102,0,0);
            segment(test,result,2,130);
            shadows(fog,result);
            System.out.println("Mist shaders linked and 53 visibility + 6 shadow checks passed on "+glGetString(GL_RENDERER));
        } finally { GpuValidationSupport.close(window); }
    }

    static void shadows(String fog,int result) {
        int test=program(null,"#version 450 core\n"
                +fog.substring(fog.indexOf("uniform sampler2D ShadowMap0"),fog.indexOf("uniform int MistTargetMode"))
                +fog.substring(fog.indexOf("float quartic_length"),fog.indexOf("uint sourceMask"))
                +"""
                layout(local_size_x=1) in;
                layout(std430,binding=0) buffer Result { int visible; };
                uniform vec3 point;
                void main(){visible=sampleSunTransmission(point).r>0.5?1:0;}
                """);
        glUseProgram(test);
        int depth=glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(depth,1,GL_DEPTH_COMPONENT32F,16,16);
        glClearTexImage(depth,0,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{1});
        // x=.25 with bias=.8 maps to texel 13, versus 10 without distortion.
        glClearTexSubImage(depth,0,13,8,0,1,1,1,GL_DEPTH_COMPONENT,GL_FLOAT,new float[]{.55f});
        glBindTextureUnit(2,depth);
        glUniform1i(glGetUniformLocation(test,"ShadowMap0"),2);
        glUniform1i(glGetUniformLocation(test,"ShadowDistortionMode"),2);
        glUniform1f(glGetUniformLocation(test,"ShadowDistortion"),.8f);
        glUniform1f(glGetUniformLocation(test,"ShadowDepthScale"),.2f);
        glUniform1f(glGetUniformLocation(test,"ShadowMapResolution"),16);
        for (var name:new String[]{"ShadowProjection","ShadowModelView"})
            glUniformMatrix4fv(glGetUniformLocation(test,name),false,new Matrix4f().get(new float[16]));
        int bound=glGetUniformLocation(test,"ShadowMapBound");
        check(test,result,new float[]{.25f,0,.8f},true);
        glUniform1i(bound,1);
        check(test,result,new float[]{.25f,0,.8f},false);
        check(test,result,new float[]{.25f,0,.2f},true);
        check(test,result,new float[]{0,0,.8f},true);
        check(test,result,new float[]{.25f,0,6},true);
        check(test,result,new float[]{2,0,.8f},true);
        glDeleteTextures(depth);
        glDeleteProgram(test);
    }

    static void fill(int field,int r,int g,int b,int a) {
        glClearTexSubImage(field,0,0,0,0,17,17,17,GL_RGBA,GL_FLOAT,new float[]{r/255f,g/255f,b/255f,a/255f});
    }

    static void segment(int test,int result,float center,int expected) {
        glUniform3f(glGetUniformLocation(test,"point"),center,0,0);
        glDispatchCompute(1,1,1);
        glMemoryBarrier(GL_ALL_BARRIER_BITS);
        glFinish();
        int[] value = new int[1];
        glGetNamedBufferSubData(result,0,value);
        if (value[0]!=expected) throw new AssertionError(center+" expected "+expected+" got "+value[0]);
    }

    static void check(int test,int result,float[] p,boolean expected) {
        glUniform3f(glGetUniformLocation(test,"point"),p[0],p[1],p[2]);
        glDispatchCompute(1,1,1);
        glMemoryBarrier(GL_ALL_BARRIER_BITS);
        glFinish();
        int[] value = new int[1];
        glGetNamedBufferSubData(result,0,value);
        int error=glGetError();
        if (error!=0 || (value[0]!=0)!=expected)
            throw new AssertionError(java.util.Arrays.toString(p)+" expected "+expected+", GL error "+error);
    }
}
