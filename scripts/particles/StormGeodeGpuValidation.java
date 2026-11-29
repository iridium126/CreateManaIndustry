import java.nio.*;
import java.nio.file.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleShaderSource;
import com.iridium126.createmanaindustry.client.particles.engine.ParticlePrograms;
import com.iridium126.createmanaindustry.client.particles.engine.UpdateResourceInterface;
import com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_STORM_GEODE;

public final class StormGeodeGpuValidation {
    static String source(String name) {
        return ParticleShaderSource.loadParticle(name, path -> {
            try {
                String text = Files.readString(Path.of("src/main/resources/assets/createmanaindustry", path));
                for (String key : new String[]{"update","spawn"}) {
                    String token = "#pragma cmi_types " + key;
                    if (text.contains(token)) text = text.replace(token, ParticleTypes.shaderHooks(key));
                }
                return text;
            } catch (Exception failure) {
                throw new IllegalStateException(path, failure);
            }
        });
    }
    static int shader(int type, String label, String s) {
        int id=GL20.glCreateShader(type);
        GL20.glShaderSource(id,s);
        GL20.glCompileShader(id);
        if(GL20.glGetShaderi(id,GL20.GL_COMPILE_STATUS)==0)throw new AssertionError(label+": "+GL20.glGetShaderInfoLog(id));
        return id;
    }
    static int program(String name, int... stages) {
        int p=GL20.glCreateProgram();
        for (int shader : stages) GL20.glAttachShader(p,shader);
        GL20.glLinkProgram(p);
        if(GL20.glGetProgrami(p,GL20.GL_LINK_STATUS)==0)throw new AssertionError(name+": "+GL20.glGetProgramInfoLog(p));
        for(int shader:stages) GL20.glDeleteShader(shader);
        System.out.println("PASS "+name);
        return p;
    }
    public static void main(String[] args) {
        if(!GLFW.glfwInit())throw new AssertionError("GLFW initialization");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_CORE_PROFILE);
        long window=GLFW.glfwCreateWindow(64,64,"geode shader check",0,0);
        if(window==0)throw new AssertionError("headless OpenGL window");
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        try {
            int v=shader(GL20.GL_VERTEX_SHADER,"geode debris vertex",source("storm_geode_debris.vsh"));
            int f=shader(GL20.GL_FRAGMENT_SHADER,"geode debris fragment",source("storm_geode_debris.fsh"));
            program("fragment draw",v,f);
            int tf=GL20.glCreateProgram();
            v=shader(GL20.GL_VERTEX_SHADER,"pack capture vertex",source("storm_geode_debris.vsh"));
            GL20.glAttachShader(tf,v);
            GL30.glTransformFeedbackVaryings(tf,new CharSequence[]{"vRelative","vNormal","vAtlasUv"},GL30.GL_INTERLEAVED_ATTRIBS);
            GL20.glLinkProgram(tf);
            if(GL20.glGetProgrami(tf,GL20.GL_LINK_STATUS)==0)throw new AssertionError(GL20.glGetProgramInfoLog(tf));
            System.out.println("PASS Iris material transform feedback");
            String prelude="#version 450 core\n"+ParticlePrograms.commonPrelude();
            String test="#define CMI_RING_REPORT\n"+source("chunks/storm_ring.glsl")+source("chunks/storm_geode.glsl")+"""
                layout(local_size_x=1) in;
                void main(){
                    vec3 target,reference;bool arrived;
                    if(cmiGeodeTarget(3u,vec3(2.2,-42.9,0.),target,reference,arrived)&&arrived){
                        cmiGeodeReport(3u);
                        cmiGeodeReport(3u);
                    }
                    uint navigation=0u;
                    if(cmiGeodeTarget(3u,vec3(1.92,36.,0.),target,reference,arrived)&&!arrived
                            &&target.y < -42. && abs(target.x-1.92)<.01) navigation|=1u;
                    if(cmiGeodeTarget(3u,vec3(8.,39.,0.),target,reference,arrived)&&!arrived
                            &&abs(target.y-36.)<.01 && abs(target.x-1.92)<.01) navigation|=2u;
                    if(cmiGeodeTarget(3u,vec3(8.,20.,0.),target,reference,arrived)&&!arrived
                            &&abs(target.y-36.)<.01 && abs(target.x-8.)<.01) navigation|=4u;
                    if(cmiGeodeTarget(3u,vec3(1.92,20.,0.),target,reference,arrived)&&!arrived
                            &&target.y < -42.) navigation|=8u;
                    imageStore(cmiStormRing, int(CMI_GEODE_READY_OFFSET+1u), uvec4(navigation));
                    vec3 axis;
                    uint phase=0u;
                    uint assignment=cmiRingSample(4u,target,reference,axis,phase);
                    cmiRingReport(assignment,phase,vec3(0,-1.75,0),vec3(-.91629786,0,0),target,reference);
                    for (uint rank=1u;rank<16u;rank++) {
                        assignment=cmiRingSample(4u+rank,target,reference,axis,phase);
                        cmiRingReport(assignment,phase,target+(rank==15u?vec3(1,0,0):vec3(0)),reference,target,reference);
                    }
                }
                """;
            int p=program("geode readiness",shader(GL43.GL_COMPUTE_SHADER,"geode readiness",prelude+test));
            GL20.glUseProgram(p);
            GL20.glUniform1i(GL20.glGetUniformLocation(p,"uStormGeodeEnabled"),1);
            GL20.glUniform1i(GL20.glGetUniformLocation(p,"uStormGeodeReport"),1);
            GL20.glUniform1i(GL20.glGetUniformLocation(p,"uStormRingEnabled"),1);
            GL20.glUniform1i(GL20.glGetUniformLocation(p,"uStormRingReport"),1);
            GL20.glUniform1f(GL20.glGetUniformLocation(p,"uStormRingSeconds"),4);
            int base=131072*16, ready=131072*4+192*64+192*4;
            var bytes=ByteBuffer.allocateDirect(base+64*80).order(ByteOrder.nativeOrder());
            bytes.putInt(3*16+12,1).putFloat(base+12,4).putFloat(base+20,35).putFloat(base+28,1).putFloat(base+76,-44);
            int buf=GL45.glCreateBuffers();
            GL45.glNamedBufferData(buf,bytes,GL15.GL_DYNAMIC_COPY);
            int inputTex=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            GL45.glTextureBuffer(inputTex,GL30.GL_R32UI,buf);
            GL45.glBindTextureUnit(SAMPLER_STORM_GEODE,inputTex);
            int report=GL45.glCreateBuffers();
            int lastRing = 131072 * 4 + 191 * 64;
            var results = ByteBuffer.allocateDirect(ready + 64 * 4 + 131072 / 8).order(ByteOrder.nativeOrder());
            for(int rank=0;rank<16;rank++)results.putInt((4+rank)*4,192|(rank<<8));
            results.putFloat(lastRing + 12, 4).putFloat(lastRing + 24, 1).putFloat(lastRing + 28, 1);
            results.putFloat(lastRing + 32, 1).putFloat(lastRing + 44, 3);
            GL45.glNamedBufferData(report, results, GL15.GL_DYNAMIC_COPY);
            int outputTex=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            GL45.glTextureBuffer(outputTex,GL30.GL_R32UI,report);
            GL42.glBindImageTexture(7,outputTex,0,false,0,GL15.GL_READ_WRITE,GL30.GL_R32UI);
            GL43.glDispatchCompute(1,1,1);
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            var read=ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
            GL45.glGetNamedBufferSubData(report,ready,read);
            if(read.getInt(0)!=1)throw new AssertionError("one GPU-ready crew member counted more or fewer than once: "+read.getInt(0));
            GL45.glGetNamedBufferSubData(report,ready+4,read);
            if(read.getInt(0)!=15)throw new AssertionError("deep shaft entry or descent waypoint failed: "+read.getInt(0));
            System.out.println("PASS geode readiness aggregation");
            System.out.println("PASS descent switches at the aligned shaft mouth");
            GL45.glGetNamedBufferSubData(report, ready - 4, read);
            if (read.getInt(0) != 0x7fff) throw new AssertionError("Ring slot 192 did not report exactly 15 ready members");
            GL45.glNamedBufferSubData(report,lastRing+44,ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).putFloat(0,2));
            GL45.glNamedBufferSubData(report,ready-4,read.putInt(0,0));
            GL43.glDispatchCompute(1,1,1);
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(report,ready-4,read);
            if (read.getInt(0) != 0) throw new AssertionError("Ring slot 192 reported ready before holding");
            System.out.println("PASS ring slot 192 and holding-only firing readiness");
            for(String name:new String[]{"dome_path.comp","update_storm_gl.comp"}) {
                String text=source(name);
                String clock="#extension GL_ARB_shader_clock : require\n";
                boolean clocked=text.contains(clock);
                text=text.replace(clock,"");
                String version="#version 450 core\n"+(clocked?clock:"")+ParticlePrograms.commonPrelude();
                int linked=program(name,shader(GL43.GL_COMPUTE_SHADER,name,version+text));
                if(name.equals("update_storm_gl.comp")) {
                    var resources=UpdateResourceInterface.verify(linked,16);
                    if(!Integer.valueOf(SAMPLER_STORM_GEODE).equals(resources.samplers().get("uStormGeodeData")))
                        throw new AssertionError("Geode sampler is missing from the production reload contract");
                    System.out.println("PASS production update resource verification");
                }
            }
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}
