import java.nio.*;
import java.nio.file.*;
import java.util.LinkedHashMap;
import java.util.function.Predicate;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionGpu;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages;
import com.iridium126.createmanaindustry.client.allaystorm.StormMovingTerrainFixture;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleShaderSource;
import com.iridium126.createmanaindustry.client.particles.engine.DisplayParameters;
import com.iridium126.createmanaindustry.client.particles.engine.ParticlePrograms;
import com.iridium126.createmanaindustry.client.particles.engine.UpdateResourceInterface;
import com.iridium126.createmanaindustry.client.particles.emitter.ParticleTypes;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_STORM_GEODE;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_STORM_MOVING;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_MOVING_POSE_WORDS;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_FORMATION_ASSEMBLY;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_FORMATION_PROJECTED;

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
    /** Execute the production release/timeout branch with a stationary, blocked member. */
    private static void shaftLifecycle(String prelude) {
        String body = prelude + source("chunks/storm_seat_target.glsl") + """
            #undef CMI_GEODE_STAGE_BASE
            #define CMI_GEODE_STAGE_BASE 4u
            #undef CMI_STATE
            #define CMI_STATE(bank,i) bank[i]
            const uint CMI_GEODE_SITE_OFFSET=0u,CMI_GEODE_SITE_WORDS=28u;
            uint starStateRead[16],starStateWrite[16];
            bool cmiStormVoxel=true,cmiDomeProbeUnknown=false,avoided=false;
            vec3 cmiNavigationReference;
            float cmiDomeCorridor(vec3 p,vec3 dir,float reach){
                cmiDomeProbeUnknown=gl_LocalInvocationID.x==3u;
                return gl_LocalInvocationID.x==1u||cmiDomeProbeUnknown?0.:reach;
            }
            vec3 cmiNavigationAvoid(uint m,vec3 p,vec3 desired,float cap){
                avoided=cmiNavigationReference.y==30.;
                return vec3(3.,3.,0.);
            }
            uint cmiGeodeSlot(uint m){return 0u;}
            vec4 cmiGeodeRow(uint at){return (at&4u)==0u?vec4(0,30,0,4):vec4(-10,0,0,0);}
            uint cmiGeodeWord(uint at){return floatBitsToUint(-10.);}
            #define CMI_GEODE_FN
            #define CMI_GEODE_OUT(T) out T
            #define CMI_GRID_PARAM
            #define CMI_GRID_ARG
            #define CMI_GRID_READ(i) (i==0u?8212u:i==1u?(8218u|(8212u<<16u)):0u)
            """ + source("chunks/storm_shaft_navigation.glsl") + """
            uint cmiNavigationExtra(uint m){return 8u;}
            void cmiNavigationCancel(uint m){starStateWrite[8]=0u;}
            layout(local_size_x=6)in;
            layout(std430,binding=0)buffer Results{uint flags[];};
            void main(){
                uint lane=gl_LocalInvocationID.x;
                for(int i=0;i<16;i++)starStateRead[i]=0u;
                if(lane==3u)starStateRead[7]=0x80000000u;
                if(lane==4u)starStateRead[7]=0x08000000u;
                bool ok=true;
                for(int step=0;step<=1201;step++){
                    for(int i=0;i<16;i++)starStateWrite[i]=starStateRead[i];
                    starStateWrite[0]=23u;
                    bool uDomePoseStorageEnabled=true,cmiOuterFlight=lane==1u||lane==2u;
                    bool cmiWaveReleased=step==0&&(lane==0u||lane==5u),cmiColumnExit=false;
                    bool waveEngaged=false,cmiShaftReturning=false,cmiShaftHandoff=false;
                    uint cmiOuterMember=0u,cmiManaRing=0u,cmiOuterCycle=9u,cmiFreeReturn=0u;
                    int uStormShaftCount=step==0?1:0;
                    float cmiStormBodyScale=1.,uDt=.05,ordinaryCap=6.,spMaxV=6.;
                    vec3 cmiManaPrior=vec3(0),vel=vec3(0),target=vec3(100);
                    vec3 pos=vec3(lane==2u?5.:0.,lane==5u&&step>0?30.:0.,0.);
            """ + source("chunks/storm_shaft_return.glsl") + """
                    bool climbing=lane!=2u&&step<(lane==5u?1:1200);
                    ok=ok&&climbing==cmiShaftReturning&&(!climbing||vel.y>0.);
                    ok=ok&&(avoided==(climbing&&lane==1u));
                    avoided=false;
                    if(lane==2u)ok=ok&&!cmiShaftHandoff&&cmiFreeReturn!=0u;
                    if(step==(lane==5u?1:1200)&&lane!=2u){
                        ok=ok&&cmiShaftHandoff;
                        starStateWrite[7]&=0x30000000u;
                    }
                    for(int i=0;i<16;i++)starStateRead[i]=starStateWrite[i];
                }
                vec4 grid=vec4(0,3,1,1);
                vec3 origin=vec3(-5,40,8),goal;
                ok=ok&&cmiShaftTarget(vec3(-4.5,21,8.5),origin,10.,grid,1.,lane,goal)>0.&&goal.y==40.;
                ok=ok&&cmiShaftTarget(vec3(-4.5,19,8.5),origin,10.,grid,1.,lane,goal)<0.;
                ok=ok&&cmiShaftTarget(vec3(-2.5,25,8.5),origin,10.,grid,1.,lane,goal)<0.;
                ok=ok&&cmiShaftTarget(vec3(-3.5,21,8.5),origin,10.,grid,1.,lane,goal)==.5
                    &&floor(goal.x)==-5.&&cmiShaftLeg(vec3(-3.5,21,8.5),goal,true).y==21.;
                flags[lane]=uint(ok);
            }
            """;
        int check=program("shaft lifecycle",shader(GL43.GL_COMPUTE_SHADER,"shaft lifecycle",body));
        int result=storage(0,words(6));
        dispatch(check);
        var output=words(6);
        GL45.glGetNamedBufferSubData(result,0,output);
        for(int lane=0;lane<6;lane++)if(output.getInt(lane*4)!=1)throw new AssertionError("Shaft lifecycle lane "+lane);
        GL15.glDeleteBuffers(result);
        GL20.glDeleteProgram(check);
        System.out.println("PASS shaft admission, latched ascent, 1200-step timeout and no re-entry");
    }

    private static void movingTerrain(String prelude) {
        int p=program("moving terrain",shader(GL43.GL_COMPUTE_SHADER,"moving terrain",
                prelude+source("chunks/storm_collision.glsl")+source("chunks/storm_seat_target.glsl")+"""
                layout(local_size_x=64) in;
                layout(std430,binding=0) buffer Result { uint result[]; };
                uniform uint scenario, pursuitLimit;
                void main(){
                    uint i=gl_GlobalInvocationID.x;
                    if(scenario==12u){
                        CmiStormBody sky=cmiStormStaticBody(vec3(.5,48,.5));
                        CmiStormBody uncached=cmiStormStaticBody(vec3(64.5,4.,.5));
                        vec3 pos=vec3(.5,31.9,.5),velocity=vec3(0.,8.,0.);
                        uint flags=cmiStormSweepBody(pos,velocity,.05);
                        result[i]=sky.complete&&!sky.occupied&&!uncached.complete&&flags==0u&&pos.y>32.?1u:0u;
                        return;
                    }
                    if(scenario==13u){
                        CmiStormBody sky=cmiStormStaticBody(vec3(2.5,48.,0.));
                        CmiStormBody body=cmiStormBody(vec3(2.5,48.,0.));
                        result[i]=sky.complete&&!sky.occupied&&body.complete&&body.occupied?1u:0u;
                        return;
                    }
                    if(scenario==11u){
                        if(i>=pursuitLimit){result[i]=0u;return;}
                        float offset=float((i>>10u)&3u)*.08;
                        vec3 pos=vec3(-3.,0.,-.5+offset),target=vec3(5.,0.,offset);
                        float cap;
                        vec3 motion=cmiSeatPursuit(pos,target,vec3(.4,0,0),false,cap);
                        CmiMovingResult corridor=cmiMovingCorridor(pos,pos+normalize(motion)*5.);
                        uint flags=cmiStormSweepBody(pos,motion,.05);
                        result[i]=1u|((corridor.hit?1u:0u)<<1u)|(flags<<2u);
                        return;
                    }
                    vec3 feet=scenario==4u?vec3(64,0,64):vec3(0,0,-2);
                    if(scenario==0u||scenario==6u)feet=vec3(0);
                    if(scenario==14u)feet=vec3(0,2,0);
                    CmiMovingResult hit=cmiMovingQuery(feet+cmiMovingFeet(),feet+cmiMovingFeet(),cmiMovingExtent(),0.,1.,false);
                    bool valid=false;
                    if(scenario==0u){
                        vec3 vel=vec3(0);
                        uint flags=cmiStormSweepBody(feet,vel,.05);
                        valid=hit.hit&&hit.time>.2&&hit.time<.6&&(flags&CMI_STORM_SWEEP_BLOCKED)!=0u&&feet.x>4.;
                    }
                    if(scenario==1u||scenario==14u)valid=hit.hit&&hit.time>.1&&hit.time<.9&&!cmiMovingBody(feet).hit;
                    if(scenario==2u)valid=cmiMovingBody(vec3(2.5,0,0)).hit&&!cmiMovingBody(vec3(1.81,0,0)).hit;
                    if(scenario==3u)valid=hit.unknown&&!hit.hit;
                    if(scenario==4u||scenario==5u)valid=!hit.hit&&!hit.unknown;
                    if(scenario==6u){
                        vec3 vel=vec3(0);
                        uint flags=cmiStormSweepBody(feet,vel,.05);
                        valid=hit.hit&&(flags&CMI_STORM_SWEEP_BLOCKED)!=0u&&feet.x<1.83&&feet.x>0.;
                    }
                    if(scenario==9u){
                        CmiMovingPoint occupied=cmiMovingPoint(vec3(-2.5,0,0),vec3(-2.5,0,0),true);
                        CmiMovingPoint oldPose=cmiMovingPoint(vec3(2.5,0,0),vec3(2.5,0,0),true);
                        CmiMovingPoint ray=cmiMovingPoint(vec3(-2.5,0,-2),vec3(-2.5,0,2),false);
                        valid=occupied.hit&&!occupied.unknown&&!oldPose.hit&&!oldPose.unknown&&ray.hit;
                    }
                    if(scenario==10u){
                        CmiMovingPoint unknown=cmiMovingPoint(vec3(-2.5,0,0),vec3(-2.5,0,0),true);
                        CmiMovingPoint outside=cmiMovingPoint(vec3(2.5,0,0),vec3(2.5,0,0),true);
                        valid=unknown.unknown&&!unknown.hit&&!outside.unknown&&!outside.hit;
                    }
                    if(scenario==7u||scenario==8u){
                        vec3 start=vec3(0.,0.,.4+float(i&15u)*.0001),end=start+vec3(2.,0.,0.);
                        if(scenario==7u){
                            for(int sampleIndex=1;sampleIndex<=8;sampleIndex++){
                                CmiMovingResult probe=cmiMovingBody(mix(start,end,float(sampleIndex)*.125));
                                if(probe.hit||probe.unknown){valid=true;break;}
                            }
                        }else{
                            CmiMovingResult probe=cmiMovingCorridor(mix(start,end,.125),end);
                            valid=probe.hit&&!probe.unknown;
                        }
                    }
                    result[i]=valid?1u:0u;
                }
                """));
        int buffer=GL45.glCreateBuffers(),texture=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
        int result=storage(0,words(65536));
        GL45.glNamedBufferData(buffer,4L*(STORM_MOVING_POSE_WORDS+8),GL15.GL_DYNAMIC_COPY);
        GL45.glTextureBuffer(texture,GL30.GL_R32UI,buffer);
        GL45.glBindTextureUnit(SAMPLER_STORM_MOVING,texture);
        var terrain=new LinkedHashMap<StormCollisionPages.Section,StormCollisionPages.Page>();
        for(int x=-1;x<=1;x++)for(int y=-1;y<=1;y++)for(int z=-1;z<=1;z++)
            terrain.put(new StormCollisionPages.Section(x,y,z),StormCollisionPages.page(1,new int[128]));
        try(var collision=new StormCollisionGpu()){
            collision.offer(terrain);
            for(int i=0;i<1000&&!collision.settled();i++){
                collision.pump(131072,50_000_000);collision.bind(p);collision.submitted();GL11.glFlush();
            }
            collision.bind(p);
            GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMovingAdvance"),1);
            for(int scenario:new int[]{0,1,2,3,4,5,14}){
                int[] pose=scenario==0?StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,-4,0,0,4,0,1)
                        :StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,0,0,0,0,scenario==1||scenario>=4?(float)Math.PI:0,2);
                // Roll the same box about Z to exercise the general 15-axis sweep.
                if(scenario==14){pose[26]=pose[25];pose[25]=0;}
                int[] geometry=scenario==0?StormMovingTerrainFixture.box(-.5f,-2,-2,.5f,2,2,0)
                        :scenario==3?StormMovingTerrainFixture.box(-1,-1,-3,1,1,-1,1)
                        :StormMovingTerrainFixture.box(2,-1,-.4f,3,1,.4f,0);
                GL45.glNamedBufferSubData(buffer,0,pose);
                GL45.glNamedBufferSubData(buffer,4L*STORM_MOVING_POSE_WORDS,geometry);
                GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMovingOn"),scenario==5?0:1);
                GL41.glProgramUniform1ui(p,GL20.glGetUniformLocation(p,"scenario"),scenario);
                dispatch(p);
                var actual=words(1);
                GL45.glGetNamedBufferSubData(result,0,actual);
                if(actual.getInt(0)!=1)throw new AssertionError("Moving terrain scenario "+scenario);
            }
            GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMovingOn"),0);
            GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMinStaticSection"),-4);
            GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMaxStaticSection"),2);
            GL41.glProgramUniform1ui(p,GL20.glGetUniformLocation(p,"scenario"),12);
            dispatch(p);
            var sky = words(1);
            GL45.glGetNamedBufferSubData(result,0,sky);
            if(sky.getInt(0)!=1)throw new AssertionError("Solid height bounds should certify sky but not in-world cache misses");
            GL45.glNamedBufferSubData(buffer,0,StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,0,48,0,0,0,2));
            GL45.glNamedBufferSubData(buffer,4L*STORM_MOVING_POSE_WORDS,StormMovingTerrainFixture.box(2,-1,-.4f,3,1,.4f,0));
            GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMovingOn"),1);
            GL41.glProgramUniform1ui(p,GL20.glGetUniformLocation(p,"scenario"),13);
            dispatch(p);
            GL45.glGetNamedBufferSubData(result,0,sky);
            if(sky.getInt(0)!=1)throw new AssertionError("An elevated Sable body was ignored above static terrain");
            GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMinStaticSection"),0);
            GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMaxStaticSection"),0);
            int timer=GL15.glGenQueries();
            GL45.glNamedBufferSubData(buffer,0,StormMovingTerrainFixture.pair(STORM_MOVING_POSE_WORDS,0,0,0,(float)Math.PI,9));
            GL20.glUseProgram(p);
            for(int scenario:new int[]{5,4,1}){
                GL41.glProgramUniform1i(p,GL20.glGetUniformLocation(p,"uStormMovingOn"),scenario==5?0:1);
                GL41.glProgramUniform1ui(p,GL20.glGetUniformLocation(p,"scenario"),scenario);
                long[] times=new long[7];
                for(int i=0;i<times.length;i++){
                    GL15.glBeginQuery(GL33.GL_TIME_ELAPSED,timer);
                    GL43.glDispatchCompute(1024,1,1);
                    GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                    times[i]=GL33.glGetQueryObjectui64(timer,GL15.GL_QUERY_RESULT);
                }
                java.util.Arrays.sort(times);
                System.out.println("Moving terrain GL 65536 query scenario="+scenario+" p50Ms="+times[3]/1e6+" maxMs="+times[6]/1e6);
            }
            GL45.glNamedBufferSubData(buffer,0,StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,0,0,0,0,0,10));
            GL45.glNamedBufferSubData(buffer,4L*STORM_MOVING_POSE_WORDS,StormMovingTerrainFixture.box(2,-1,-.4f,3,1,.4f,0));
            for(int scenario:new int[]{7,8}){
                GL41.glProgramUniform1ui(p,GL20.glGetUniformLocation(p,"scenario"),scenario);
                long[] times=new long[7];
                for(int i=0;i<times.length;i++){
                    GL15.glBeginQuery(GL33.GL_TIME_ELAPSED,timer);
                    GL43.glDispatchCompute(1024,1,1);
                    GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                    times[i]=GL33.glGetQueryObjectui64(timer,GL15.GL_QUERY_RESULT);
                }
                var blocked=words(1);
                GL45.glGetNamedBufferSubData(result,0,blocked);
                if(blocked.getInt(0)!=1)throw new AssertionError("Moving terrain did not block corridor scenario "+scenario);
                java.util.Arrays.sort(times);
                System.out.println("Moving terrain GL 65536 corridors samples="+(scenario==7?8:1)+" p50Ms="+times[3]/1e6);
            }
            GL15.glDeleteQueries(timer);
            geodePressure(p,buffer,result);
            GL45.glNamedBufferSubData(buffer,0,
                    StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,0,0,0,0,(float)Math.PI,11));
            for(int scenario=9;scenario<=10;scenario++){
                GL45.glNamedBufferSubData(buffer,4L*STORM_MOVING_POSE_WORDS,
                        StormMovingTerrainFixture.box(2,-1,-.4f,3,1,.4f,scenario-9));
                GL41.glProgramUniform1ui(p,GL20.glGetUniformLocation(p,"scenario"),scenario);
                dispatch(p);
                var actual=words(1);
                GL45.glGetNamedBufferSubData(result,0,actual);
                if(actual.getInt(0)!=1)throw new AssertionError("Current-pose point query scenario "+scenario);
            }
            int[] wall=new int[128];
            for(int y=0;y<16;y++)for(int z=0;z<16;z++){
                int cell=(y*16+z)*16+2;wall[cell>>>5]|=1<<(cell&31);
            }
            terrain.put(new StormCollisionPages.Section(0,0,0),StormCollisionPages.page(2,wall));
            collision.offer(terrain);
            for(int i=0;i<1000&&!collision.settled();i++){
                collision.pump(131072,50_000_000);collision.bind(p);collision.submitted();GL11.glFlush();
            }
            collision.bind(p);
            GL45.glNamedBufferSubData(buffer,0,StormMovingTerrainFixture.scene(STORM_MOVING_POSE_WORDS,-4,0,0,4,0,1));
            GL45.glNamedBufferSubData(buffer,4L*STORM_MOVING_POSE_WORDS,StormMovingTerrainFixture.box(-.5f,-2,-2,.5f,2,2,0));
            GL41.glProgramUniform1ui(p,GL20.glGetUniformLocation(p,"scenario"),6);
            dispatch(p);
            var actual=words(1);
            GL45.glGetNamedBufferSubData(result,0,actual);
            if(actual.getInt(0)!=1)throw new AssertionError("Moving collision pushed the crew through a static wall");
        }finally{
            GL20.glDeleteProgram(p);GL11.glDeleteTextures(texture);GL15.glDeleteBuffers(buffer);GL15.glDeleteBuffers(result);
        }
    }

    private static void geodePressure(int program,int terrain,int result) {
        int timer=GL15.glGenQueries();
        GL20.glUseProgram(program);
        GL41.glProgramUniform1ui(program,GL20.glGetUniformLocation(program,"scenario"),11);
        GL45.glNamedBufferSubData(terrain,4L*STORM_MOVING_POSE_WORDS,
                StormMovingTerrainFixture.box(-1,-2,-2,1,2,2,0));
        try {
            for(int limit:new int[]{4096,64}){
                GL41.glProgramUniform1ui(program,GL20.glGetUniformLocation(program,"pursuitLimit"),limit);
                long[] samples=new long[100];
                for(int i=0;i<samples.length+10;i++){
                    float sway=(float)Math.sin(i*.15)*.7f;
                    GL45.glNamedBufferSubData(terrain,0,
                            StormMovingTerrainFixture.pair(STORM_MOVING_POSE_WORDS,sway,0,0,.07f,i+1));
                    GL15.glBeginQuery(GL33.GL_TIME_ELAPSED,timer);
                    GL43.glDispatchCompute(64,1,1);
                    GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                    long ns=GL33.glGetQueryObjectui64(timer,GL15.GL_QUERY_RESULT);
                    if(i>=10)samples[i-10]=ns;
                }
                GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT|GL43.GL_SHADER_STORAGE_BARRIER_BIT);
                var results=words(4096);
                GL45.glGetNamedBufferSubData(result,0,results);
                int pursuing=0;
                for(int i=0;i<4096;i++)pursuing+=results.getInt(i*4)&1;
                if(pursuing!=limit)throw new AssertionError("Incorrect OpenGL pursuit count "+pursuing);
                java.util.Arrays.sort(samples);
                System.out.printf(java.util.Locale.ROOT,"OpenGL geode collision candidates=4096 pursuitPeak=%d p95Ms=%.3f p99Ms=%.3f%n",
                        pursuing,samples[94]/1e6,samples[98]/1e6);
            }
        }finally{GL15.glDeleteQueries(timer);}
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

            // Fill every slot with borrowed return work, then introduce outer requests.
            // Keep the first 256 search records alive so admission must reclaim 16 slots.
            state.putInt(cursorWord*4,0);
            GL45.glNamedBufferSubData(next,0,state);
            dispatch(program);
            var outerId=words(1);
            outerId.putInt(0,0x80000001);
            for(int member=limit;member<count;member++)
                GL45.glNamedBufferSubData(next,(StarfallGpuBuffers.DOME_PATH_BASE+member*12)*4L,outerId);
            dispatch(program);
            GL45.glGetNamedBufferSubData(next,StarfallGpuBuffers.DOME_PATH_BASE*4L,output);
            int ordinary=0,outer=0;
            for(int member=0;member<count;member++)if((output.getInt(member*48+4)&15)==2){
                if(member<limit)ordinary++;else outer++;
            }
            if(ordinary!=240||outer!=16)throw new AssertionError("Mixed grants "+ordinary+"/"+outer);

            // Spare capacity cannot raise the outer cap, including across dispatches.
            for(int member=0;member<count;member++)
                state.putInt((StarfallGpuBuffers.DOME_PATH_BASE+member*12)*4,member==0?0xfffffffe:0x80000001);
            GL45.glNamedBufferSubData(next,0,state);
            dispatch(program);
            dispatch(program);
            GL45.glGetNamedBufferSubData(next,StarfallGpuBuffers.DOME_PATH_BASE*4L,output);
            for(int member=0;member<count;member++){
                int expected=member<=16?2:1;
                if((output.getInt(member*48+4)&15)!=expected)throw new AssertionError("Outer cap or crew classification at "+member);
            }
            System.out.println("PASS outer cap, borrowed slot reclamation and released crew classification");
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
                .putFloat(16,2).putFloat(20,3).putFloat(24,4).putFloat(32,1).putFloat(52,20);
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
            String prelude="#version 450 core\n"+ParticlePrograms.commonPrelude();
            shaftLifecycle(prelude);
            movingTerrain(prelude);
            String test="#define CMI_RING_REPORT\nuniform float uTimeSec;\n"
                    +source("chunks/storm_ring.glsl")+source("chunks/storm_geode.glsl")
                    +source("chunks/dome_pose_math.glsl")+source("chunks/gather_motion.glsl")+"""
                layout(local_size_x=1) in;
                bool catchMovingSeat(float seatSpeed,float worldCap){
                    const float dt=.05;
                    vec3 position=vec3(-6.,0.,0.),velocity=vec3(6.,0.,0.);
                    vec3 seat=vec3(0.),reference=vec3(seatSpeed,0.,0.);
                    for(int step=0;step<120;step++){
                        if(cmiGeodeCanAttach(position,velocity,seat,reference))return true;
                        float cap;
                        vec3 desired=cmiSeatPursuit(position,seat,reference,false,cap);
                        float speed=length(desired);
                        if(speed>worldCap)desired*=worldCap/speed;
                        velocity=cmiSeatPursuitVelocity(velocity,desired,dt);
                        position+=velocity*dt;
                        seat+=reference*dt;
                    }
                    return false;
                }
                bool smoothMouthFlight(){
                    const float dt=.05;
                    vec3 mouth=vec3(0.,4.,0.),position=vec3(1.5,0.,0.),velocity=vec3(7.,0.,0.),waypoint=vec3(0.);
                    float cap;
                    waypoint=cmiShaftWaypoint(position,mouth,2.,1.,42u);
                    for(int i=0;i<80&&position.y<mouth.y;i++){
                        vec3 desired=cmiShaftDesired(position,waypoint,6.,cap);
                        if(length(desired)>6.001)return false;
                        vec3 next=cmiGeodeVelocity(velocity,desired,dt);
                        if(length(next-velocity)>.901)return false;
                        velocity=next;
                        position+=velocity*dt;
                    }
                    if(position.y<mouth.y||velocity.y<2.||length(position.xz)>1.75)return false;
                    vec3 desired=vec3(6.,0.,0.);
                    for(int i=0;i<25;i++){
                        vec3 next=cmiGatherVelocity(velocity,desired,6.,dt);
                        if(length(next-velocity)>.901)return false;
                        float alignment=dot(normalize(velocity),normalize(next));
                        if(alignment<cos(3.141592654*dt)-.0001)return false;
                        if(cmiShaftHandoffDone(next,desired,6.,0.))return i>0;
                        velocity=next;
                    }
                    return false;
                }
                void main(){
                    vec3 target,reference,seat;
                    uint at=cmiGeodeSiteAt(1u),progress=0u;
                    bool entering=false;
                    if(cmiGeodeSeat(3u,seat,reference)&&cmiGeodeCanAttach(seat,reference,seat,reference)){
                        cmiGeodeReport(3u);
                        cmiGeodeReport(3u);
                    }
                    uint navigation=0u;
                    target=cmiGeodeStaticTarget(3u,at,vec3(8.,20.,0.),seat,progress,entering);
                    if(entering&&distance(target,vec3(8.,36.,0.))<.01)navigation|=1u;
                    target=cmiGeodeStaticTarget(3u,at,vec3(8.,39.,0.),seat,progress,entering);
                    if(entering&&distance(target,vec3(2.2,36.,0.))<.01)navigation|=2u;
                    vec3 mouth=vec3(2.2,36.,0.);
                    target=cmiGeodeStaticTarget(3u,at,mouth,seat,progress,entering);
                    if(progress==1u&&!entering&&distance(target,seat)<.01){
                        float cap;
                        vec3 desired=cmiGeodeDesired(mouth,target,vec3(0.),false,cap);
                        vec3 velocity=cmiGeodeVelocity(vec3(-3.,0.,0.),desired,.05);
                        if(velocity.y<-.5&&length(velocity)>2.)navigation|=4u;
                    }
                    progress=0u;cmiGeodeSeat(7u,seat,reference);
                    target=cmiGeodeStaticTarget(7u,at,vec3(-2.,36.,1.),seat,progress,entering);
                    if(entering&&progress==1u&&distance(target,vec3(.5,34.2,1.5))<.01)navigation|=8u;
                    target=cmiGeodeStaticTarget(7u,at,target,seat,progress,entering);
                    if(!entering&&progress==2u&&distance(target,seat)<.01)navigation|=16u;
                    imageStore(cmiStormRing, int(CMI_GEODE_READY_OFFSET+1u), uvec4(navigation));
                    bool seated=cmiGeodeSeat(20u,target,reference)&&cmiGeodeIdentity(20u)==0x01000001u
                        &&distance(target,vec3(4,2.7,0))<.0001&&distance(reference,vec3(-3,2,3))<.0001;
                    imageStore(cmiStormRing,int(CMI_GEODE_READY_OFFSET+2u),uvec4(seated?1u:0u));
                    vec3 underside=cmiGeodeFeet(vec3(1.,-.5,0.)),moving=vec3(4.,2.,0.);float cap;
                    vec3 follow=cmiGeodeDesired(underside,underside,moving,false,cap),waypoint;
                    bool dock=cmiGeodeCanAttach(underside,follow,underside,moving)&&distance(follow,moving)<.0001;
                    vec3 outside=vec3(0.,4.,0.);
                    for(int j=0;j<8;j++){
                        if(!cmiSeatDockWaypoint(false,0u,vec4(0,0,0,1),0u,1u,outside,underside,vec3(0.),3.,waypoint))break;
                        dock=dock&&length((outside+waypoint)*.5)>3.
                            &&dot(normalize(waypoint),underside)>dot(normalize(outside),underside);
                        outside=waypoint;
                    }
                    dock=dock&&outside.y<0.&&dot(normalize(outside),normalize(underside))>=.90;
                    cmiSeatDockWaypoint(false,0u,vec4(0,0,0,1),0u,2u,outside,underside,vec3(0.),3.,waypoint);
                    dock=dock&&length(waypoint)>4.&&dot(normalize(waypoint),normalize(underside))>.999;
                    imageStore(cmiStormRing,int(CMI_GEODE_READY_OFFSET+3u),uvec4(dock?1u:0u));
                    vec3 lowWaypoint;
                    bool below=cmiSeatDockWaypoint(false,0u,vec4(0,0,0,1),1u,1u,vec3(-6.,0.,0.),vec3(0.,-5.,0.),vec3(0.),5.,lowWaypoint)
                            &&lowWaypoint.y<0.&&length(lowWaypoint)>5.;
                    uint freeProgress=0u;
                    vec3 freeSeat=vec3(1.,10.,2.);
                    vec3 freeTarget=cmiGeodeStaticTarget(3u,cmiGeodeSiteAt(3u),vec3(-8.,2.,0.),freeSeat,freeProgress,entering);
                    bool directAssembly=!entering&&freeProgress==0u&&distance(freeTarget,freeSeat)<.001;
                    uint lipProgress=0u;
                    vec3 lip=cmiGeodeStaticTarget(8u,cmiGeodeSiteAt(4u),vec3(1.5,64.,.5),vec3(.5,56.2,.5),lipProgress,entering);
                    directAssembly=directAssembly&&entering&&lipProgress==2u&&distance(lip,vec3(1.5,56.2,.5))<.01;
                    vec3 localDock;
                    directAssembly=directAssembly&&cmiSeatDockWaypoint(true,5u,vec4(0,0,0,1),0u,2u,vec3(0),freeSeat,
                            vec3(0),96.,localDock)&&distance(localDock,freeSeat+vec3(1,0,0))<.01;
                    imageStore(cmiStormRing,int(CMI_GEODE_READY_OFFSET+4u),uvec4((below?1u:0u)|(directAssembly?2u:0u)));
                    bool pursuit=catchMovingSeat(13.,16.)&&catchMovingSeat(18.,1e9)&&!catchMovingSeat(18.,16.);
                    imageStore(cmiStormRing,int(CMI_GEODE_READY_OFFSET+5u),uvec4(pursuit?1u:0u));
                    vec3 translating=vec3(10.,0.,0.);
                    bool capture=cmiGeodeSweptArrival(vec3(-.9,0.,0.),vec3(.4,0.,0.),vec3(0.),translating,.05)
                        &&cmiGeodeSweptArrival(vec3(-.9,.2,0.),vec3(.4,.2,0.),vec3(0.),translating,.05)
                        &&!cmiGeodeSweptArrival(vec3(-.9,.2,0.),vec3(.55,.2,0.),vec3(0.),translating,.05)
                        &&cmiGeodeSweptArrival(vec3(-.9,0.,0.),vec3(.55,0.,0.),vec3(0.),translating,.05)
                        &&cmiGeodeInReach(vec3(8.,0.,0.),vec3(0.))
                        &&!cmiGeodeInReach(vec3(8.01,0.,0.),vec3(0.))
                        &&distance(cmiGeodeStandOff(vec3(9.,0.,0.),vec3(0.)),vec3(3.5,0.,0.))<.001
                        &&distance(cmiGeodeIntercept(vec3(-.5,0.,0.),vec3(0.),translating,.05),translating)<.001
                        &&!cmiGeodeSweptArrival(vec3(-.9,0.,0.),vec3(.8,0.,0.),vec3(0.),translating,.05);
                    imageStore(cmiStormRing,int(CMI_GEODE_READY_OFFSET+6u),uvec4(capture?1u:0u));
                    vec3 shaft=vec3(12.,30.,8.),p=vec3(13.,18.,9.);
                    vec3 guide=cmiShaftWaypoint(p,shaft,4.,1.,195u);
                    bool returns=guide.y==shaft.y&&distance(guide.xz,p.xz)<=.351
                        &&guide==cmiShaftWaypoint(p,shaft,4.,1.,195u)
                        &&cmiShaftClearance(p,shaft,4.,18.)>=0.
                        &&cmiShaftClearance(vec3(16.,18.,8.),shaft,4.,18.)==0.
                        &&cmiShaftClearance(vec3(17.,18.,8.),shaft,4.,18.)<0.
                        &&cmiShaftClearance(vec3(12.,17.,8.),shaft,4.,18.)<0.
                        &&cmiShaftClearance(shaft,shaft,4.,18.)<0.
                        &&!cmiShaftFinished(18.,30.,59.95)&&cmiShaftFinished(18.,30.,60.)
                        &&cmiShaftFinished(30.,30.,.05);
                    imageStore(cmiStormRing,int(CMI_GEODE_READY_OFFSET+7u),uvec4(returns&&smoothMouthFlight()?1u:0u));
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
            GL20.glUniform1f(GL20.glGetUniformLocation(p,"uTimeSec"),4);
            int memberStride=80, base=131072*memberStride, ready=131072*4+192*64+192*4;
            int stride=112;
            var bytes=ByteBuffer.allocateDirect(base+64*stride).order(ByteOrder.nativeOrder());
            bytes.putFloat(3*memberStride,2.2f).putFloat(3*memberStride+4,1.1f).putInt(3*memberStride+12,1)
                    .putFloat(base+4,-44).putFloat(base+12,4).putFloat(base+20,36).putFloat(base+28,1)
                    .putFloat(base+36,-44).putFloat(base+60,1).putFloat(base+76,36).putFloat(base+92,4);
            bytes.putFloat(7*memberStride,-2).putFloat(7*memberStride+4,1).putFloat(7*memberStride+8,1)
                    .putInt(7*memberStride+12,1).putInt(7*memberStride+20,1).putInt(7*memberStride+32,(1022<<10)|(1<<20));
            // A nonzero radius must not change an explicit free assembly.
            bytes.putFloat(base+2*stride+92,7).putFloat(base+2*stride+108,STORM_FORMATION_ASSEMBLY);
            bytes.putFloat(base+3*stride+108,STORM_FORMATION_PROJECTED).putFloat(base+3*stride+20,64);
            bytes.putInt(8*memberStride+20,2).putInt(8*memberStride+32,1).putInt(8*memberStride+36,1|(1016<<10));
            int carried=base+stride;
            float halfTurn=(float)Math.sqrt(.5);
            bytes.putFloat(20*memberStride,2).putInt(20*memberStride+12,2).putFloat(carried+28,3)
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
            GL45.glGetNamedBufferSubData(report,ready+64*4,read);
            if(read.getInt(0)!=(1<<3))throw new AssertionError("duplicate docking changed the member bitmap: "+read.getInt(0));
            GL45.glGetNamedBufferSubData(report,ready+4,read);
            if(read.getInt(0)!=31)throw new AssertionError("Expected seat-aligned mouth waypoints, direct descent and static detour: "+read.getInt(0));
            GL45.glGetNamedBufferSubData(report,ready+8,read);
            if(read.getInt(0)!=1)throw new AssertionError("Local seat transform or angular release velocity");
            GL45.glGetNamedBufferSubData(report,ready+12,read);
            if(read.getInt(0)!=1)throw new AssertionError("Underbody docking lanes and rigid-body approach velocity");
            GL45.glGetNamedBufferSubData(report,ready+16,read);
            if(read.getInt(0)!=3)throw new AssertionError("Lower bypass or direct sphere assembly failed: "+read.getInt(0));
            GL45.glGetNamedBufferSubData(report,ready+20,read);
            if(read.getInt(0)!=1)throw new AssertionError("Moving seat pursuit must account for seat velocity above a fixed world-space cap");
            GL45.glGetNamedBufferSubData(report,ready+24,read);
            if(read.getInt(0)!=1)throw new AssertionError("Swept docking missed a moving seat or accepted an out-of-range snap");
            GL45.glGetNamedBufferSubData(report,ready+28,read);
            if(read.getInt(0)!=1)throw new AssertionError("Shaft return failed to keep its waypoint or steer smoothly through the mouth");
            System.out.println("PASS shaft return waypoint and bounded exit turn");
            System.out.println("PASS geode readiness aggregation");
            System.out.println("PASS descent switches at the aligned shaft mouth");
            System.out.println("PASS pre-lift routes and packed 3D detour knots");
            System.out.println("PASS direct sphere flight, lower shell bypass and 18 blocks/s seat pursuit with feed-forward; fixed 16 blocks/s cap cannot catch it");
            GL45.glGetNamedBufferSubData(report, ready - 4, read);
            if (read.getInt(0) != 0x7fff) throw new AssertionError("Ring slot 192 did not report exactly 15 ready members");
            GL45.glNamedBufferSubData(report,lastRing+44,ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).putFloat(0,2));
            GL45.glNamedBufferSubData(report,ready-4,read.putInt(0,0));
            GL43.glDispatchCompute(1,1,1);
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT|GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(report,ready-4,read);
            if (read.getInt(0) != 0) throw new AssertionError("Ring slot 192 reported ready before holding");
            System.out.println("PASS ring slot 192 and holding-only firing readiness");
            for(String name:new String[]{"dome_path.comp","update_storm_gl.comp","display.comp","storm_projection.comp","allay_animate.comp","pose_cache.comp"}) {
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
                    if(!Integer.valueOf(SAMPLER_STORM_MOVING).equals(resources.samplers().get("uStormMovingTerrain")))
                        throw new AssertionError("Moving terrain sampler is missing from the production reload contract");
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
