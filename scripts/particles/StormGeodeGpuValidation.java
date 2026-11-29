import java.nio.*;
import java.nio.file.*;
import java.util.LinkedHashMap;
import java.util.function.Predicate;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionGpu;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleShaderSource;
import com.iridium126.createmanaindustry.client.particles.engine.DisplayParameters;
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
    private static ByteBuffer words(int count) {
        return ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder());
    }
    private static int storage(int binding, ByteBuffer payload) {
        int buffer=GL45.glCreateBuffers();
        GL45.glNamedBufferData(buffer,payload,GL15.GL_DYNAMIC_COPY);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER,binding,buffer);
        return buffer;
    }
    private static void dispatch(int program) {
        GL20.glUseProgram(program);
        GL43.glDispatchCompute(1,1,1);
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
    }
    private static void returnScheduling(int program) {
        int count=384, limit=StarfallGpuBuffers.DOME_PATH_TASK_COUNT;
        var state=words(StarfallGpuBuffers.STATE_WORDS);
        for(int member=0;member<count;member++){
            int record=StarfallGpuBuffers.DOME_PATH_BASE+member*12;
            state.putInt(member*8,42).putInt(member*8+4,6);
            state.putInt(record*4,42).putInt(record*4+4,(member<<15)|1);
            state.putInt((StarfallGpuBuffers.NAV_EXTRA+member*16)*4,2);
        }
        for(int word=0;word<count/32;word++)state.putInt((StarfallGpuBuffers.DOME_PATH_REQUESTS+word)*4,-1);
        state.putInt((StarfallGpuBuffers.DOME_PATH_CONTROL+1)*4,count);
        int data=storage(26,words(StarfallGpuBuffers.DATA_WORDS)), next=storage(28,state), indirect=storage(29,words(3));
        var output=words(count*12);
        try {
            dispatch(program);
            GL45.glGetNamedBufferSubData(next,StarfallGpuBuffers.DOME_PATH_BASE*4L,output);
            for(int member=0;member<count;member++){
                int expected=member<limit?2:1;
                if((output.getInt(member*48+4)&15)!=expected)throw new AssertionError("First fair admission at "+member);
            }
            // Reissue the first cohort and preserve the cursor. The older unserved tail must run before retries.
            var cursor=words(1);
            int cursorWord=StarfallGpuBuffers.DOME_PATH_CONTROL+17;
            GL45.glGetNamedBufferSubData(next,cursorWord*4L,cursor);
            if(cursor.getInt(0)!=limit)throw new AssertionError("Return cursor did not advance past its admitted cohort");
            state.putInt(cursorWord*4,cursor.getInt(0));
            GL45.glNamedBufferSubData(next,0,state);
            dispatch(program);
            GL45.glGetNamedBufferSubData(next,StarfallGpuBuffers.DOME_PATH_BASE*4L,output);
            for(int member=limit;member<count;member++)
                if((output.getInt(member*48+4)&15)!=2)throw new AssertionError("Return member starved at "+member);
            System.out.println("PASS 256 return grants and stable-member rotation");
        } finally {
            GL15.glDeleteBuffers(data);GL15.glDeleteBuffers(next);GL15.glDeleteBuffers(indirect);
        }
    }
    private static void depenetration(String prelude) {
        int prepare=program("depenetration prepare",shader(GL43.GL_COMPUTE_SHADER,"prepare",prelude+source("storm_depenetration_prepare.comp")));
        int schedule=program("depenetration schedule",shader(GL43.GL_COMPUTE_SHADER,"schedule",prelude+source("storm_depenetration_schedule.comp")));
        int search=program("depenetration search",shader(GL43.GL_COMPUTE_SHADER,"search",prelude+source("storm_depenetration.comp")));
        try {
            escape(prepare,schedule,search,p->p[1]==1,false);
            escape(prepare,schedule,search,p->Math.abs(p[0])<10&&Math.abs(p[1])<10&&Math.abs(p[2])<10,true);
            System.out.println("PASS partial-body push and deep directional escape");
        } finally {
            GL20.glDeleteProgram(prepare);GL20.glDeleteProgram(schedule);GL20.glDeleteProgram(search);
        }
    }
    private static void escape(int prepare,int schedule,int search,Predicate<int[]> solid,boolean deep) {
        var pages=new LinkedHashMap<StormCollisionPages.Section,StormCollisionPages.Page>();
        for(int x=-1;x<=1;x++)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++){
            int[] bits=new int[128];
            for(int cell=0;cell<4096;cell++)if(solid.test(new int[]{x*16+(cell&15),y*16+(cell>>>8),z*16+((cell>>>4)&15)}))
                bits[cell>>>5]|=1<<(cell&31);
            pages.put(new StormCollisionPages.Section(x,y,z),StormCollisionPages.page(1,bits));
        }
        int member=64, extra=StarfallGpuBuffers.NAV_EXTRA+member*16;
        var state=words(StarfallGpuBuffers.STATE_WORDS);
        state.putInt((StarfallGpuBuffers.DEPEN_MASK+member/32)*4,1)
                .putInt((StarfallGpuBuffers.DEPEN_CONTROL+9)*4,1).putInt((extra+1)*4,1).putInt((extra+15)*4,1);
        var particle=words(16).putFloat(0,.5f).putFloat(4,.65f).putFloat(8,.5f).putFloat(12,member+1)
                .putFloat(16,2).putFloat(20,3).putFloat(24,4).putFloat(52,20);
        int[] buffers={storage(1,particle),storage(3,words(4).putInt(0,1)),storage(5,words(80).putFloat(18*16,1)),
                storage(28,state),storage(29,words(3)),storage(26,words(StarfallGpuBuffers.DATA_WORDS))};
        try(var collision=new StormCollisionGpu()){
            collision.offer(pages);
            for(int i=0;i<1000&&!collision.settled();i++){
                collision.pump(131072,50_000_000);collision.bind(search);collision.submitted();GL11.glFlush();
            }
            if(!collision.settled())throw new AssertionError("Collision pages failed to publish");
            collision.bind(schedule);collision.bind(search);
            for(int stage:new int[]{schedule,search})GL41.glProgramUniform1ui(stage,GL20.glGetUniformLocation(stage,"uStormFrame"),1);
            GL41.glProgramUniform1i(search,GL20.glGetUniformLocation(search,"uStormCollisionEnabled"),1);
            dispatch(prepare);dispatch(schedule);dispatch(search);
            GL45.glGetNamedBufferSubData(buffers[0],0,particle);
            if(deep){
                double dx=particle.getFloat(0)-.5,dy=particle.getFloat(4)-.65,dz=particle.getFloat(8)-.5;
                double distance=Math.sqrt(dx*dx+dy*dy+dz*dz);
                if(distance<=8||distance>16)throw new AssertionError("Unexpected deep escape distance "+distance);
            }else if(particle.getFloat(4)>.401f||particle.getFloat(16)!=2||particle.getFloat(20)!=0||particle.getFloat(24)!=4)
                throw new AssertionError("Shortest roof push must preserve tangential velocity");
        } finally {
            for(int buffer:buffers)GL15.glDeleteBuffers(buffer);
        }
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
                    bool seated=cmiGeodeSeat(20u,target,reference)&&cmiGeodeIdentity(20u)==0x01000001u
                        &&distance(target,vec3(4,3,0))<.0001&&distance(reference,vec3(-3,2,3))<.0001;
                    imageStore(cmiStormRing,int(CMI_GEODE_READY_OFFSET+2u),uvec4(seated?1u:0u));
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
            var bytes=ByteBuffer.allocateDirect(base+64*96).order(ByteOrder.nativeOrder());
            bytes.putInt(3*16+12,1).putFloat(base+12,4).putFloat(base+20,35).putFloat(base+28,1).putFloat(base+76,-44);
            int carried=base+96;
            float halfTurn=(float)Math.sqrt(.5);
            bytes.putFloat(20*16,2).putInt(20*16+12,2).putFloat(carried+28,3)
                    .putFloat(carried+32,4).putFloat(carried+36,3).putFloat(carried+40,2).putInt(carried+44,0x01000001)
                    .putFloat(carried+52,halfTurn).putFloat(carried+60,halfTurn)
                    .putFloat(carried+64,1).putFloat(carried+68,2).putFloat(carried+72,3).putFloat(carried+84,2);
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
            GL45.glGetNamedBufferSubData(report,ready+8,read);
            if(read.getInt(0)!=1)throw new AssertionError("Local seat transform or angular release velocity");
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
            for(String name:new String[]{"dome_path.comp","update_storm_gl.comp","display.comp","storm_projection.comp"}) {
                String text=source(name);
                String clock="#extension GL_ARB_shader_clock : require\n";
                boolean clocked=text.contains(clock);
                text=text.replace(clock,"");
                String version="#version 450 core\n"+(clocked?clock:"")
                        +(name.equals("display.comp")?DisplayParameters.prelude():"")+ParticlePrograms.commonPrelude();
                int linked=program(name,shader(GL43.GL_COMPUTE_SHADER,name,version+text));
                if(name.equals("dome_path.comp")) returnScheduling(linked);
                if(name.equals("update_storm_gl.comp")) {
                    var resources=UpdateResourceInterface.verify(linked,16);
                    if(!Integer.valueOf(SAMPLER_STORM_GEODE).equals(resources.samplers().get("uStormGeodeData")))
                        throw new AssertionError("Geode sampler is missing from the production reload contract");
                    System.out.println("PASS production update resource verification");
                }
            }
            depenetration(prelude);
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}
