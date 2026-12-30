import com.iridium126.createmanaindustry.client.particles.shaderpack.*;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ModelShaderOptimization.Stages;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import java.nio.file.*;
import java.util.*;
import static org.lwjgl.opengl.GL45C.*;

final class StormVariantProbe {
    // Frozen P1 selection for the comparison harness.
    public static boolean useFlatHit(String pack) {
        return switch (pack) {
            case "Complementary Unbound 5.9.3", "Sildur Vibrant 2.02 Extreme", "Solas 3.8" -> true;
            default -> false;
        };
    }

    /** Restore the previous emitter and per-particle color for a true P1 baseline. */
    static Stages p1Color(Stages s){
        String vertex=s.vertex().replaceAll("const vec3 baseTint = vec3\\(1.0f?\\);", """
                    float life = clamp(p3.x / max(p3.y, 1e-5), 0.0, 1.0);
                    int cc = max(1, min(8, int(gone ? 1 : sizeAndColor.z)));
                    vec4 tint = vec4(1.0);
                    if (!gone) {
                        if (cc <= 1) tint = texelFetch(cmi_Emitters, int(hb + 8u));
                        else {
                            float x = life * float(cc - 1);
                            int i = min(cc - 2, int(floor(x)));
                            float f = fract(x);
                            vec4 c0 = texelFetch(cmi_Emitters, int(hb + 8u) + i);
                            vec4 c1 = texelFetch(cmi_Emitters, int(hb + 8u) + min(cc - 1, i + 1));
                            tint = mix(c0, c1, f);
                        }
                    }
                    vec3 baseTint = tint.rgb * p2.rgb;
                    """);
        if(vertex.equals(s.vertex()))throw new AssertionError("Missing model base color");
        return new Stages(vertex,s.geometry(),s.tessControl(),s.tessEval(),s.fragment());
    }
    static String flat(String s){
        return s.replace("varying vec2 texCoord, lmCoord;", "varying vec2 texCoord;\nflat varying vec2 lmCoord;")
            .replaceAll("(?<!flat )\\b(varying|in|out) (vec2 (cmi_HitRA|lmCoord|light_levels)|vec4 (color|glColor|tint)|vec3 sunVec, upVec, eastVec);","flat $0");
    }
    static String change(String s,String name){
        s=flat(s);
        return name.equals("face")?s.replaceAll("(?<!flat )\\b(varying|in|out) vec[34] normal;","flat $0"):s;
    }
    static final class Tiles implements AutoCloseable{
        int order=glCreateBuffers(),view=glCreateTextures(GL_TEXTURE_BUFFER),program;
        final int group,dispatchGroups;
        Tiles(ModelMergeProductionFixture f,String spec)throws Exception{
            boolean production=spec==null;
            String[] parts=(production?"1024-16-row":spec).split("-");
            if(parts.length!=3)throw new IllegalArgumentException(spec);
            group=Integer.parseInt(parts[0]);
            int scale=Integer.parseInt(parts[1]);
            if(!List.of(256,512,1024,2048,4096).contains(group)||scale<1||scale>128||
                    !List.of("row","z").contains(parts[2]))throw new IllegalArgumentException(spec);
            dispatchGroups=production?ModelMergeProductionFixture.CAP/1024:
                    (f.order[ModelMergeProductionFixture.CAP*4]+group-1)/group;
            glNamedBufferData(order,f.order.length*4L,GL_DYNAMIC_COPY);
            glTextureBuffer(view,GL_RG32UI,order);
            String source=Files.readString(Path.of("src/main/resources/assets/createmanaindustry/shaders/particles/storm_body_tiles.comp"));
            // Specialize the production kernel for the sweep. Reject stale source patterns.
            for(String token:List.of("keys[1024]","1024u","1023u","j<512u","<<10u",
                    "16.0/","+32.0","63.0","xy.y*64u+xy.x"))
                if(!source.contains(token))throw new AssertionError("Tile shader changed: "+token);
            source=source
                    .replace("1024u",group+"u").replace("keys[1024]","keys["+group+"]")
                    .replace("j<512u","j<"+(group/2)+"u").replace("1023u",(group-1)+"u")
                    .replace("<<10u","<<"+Integer.numberOfTrailingZeros(group)+"u")
                    .replace("16.0/",scale+".0/").replace("+32.0","+"+(scale*2)+".0")
                    .replace("63.0",(scale*4-1)+".0").replace("*64u","*"+(scale*4)+"u");
            if(parts[2].equals("z"))source=source.replace("xy.y*"+(scale*4)+"u+xy.x","spread(xy.x)|(spread(xy.y)<<1u)")
                    .replace("void main()", """
                            uint spread(uint x){
                                x=(x|(x<<8u))&0x00ff00ffu;
                                x=(x|(x<<4u))&0x0f0f0f0fu;
                                x=(x|(x<<2u))&0x33333333u;
                                return (x|(x<<1u))&0x55555555u;
                            }
                            void main()""");
            program=glCreateShaderProgramv(GL_COMPUTE_SHADER,"#version 450 core\n"+source);
            if(glGetProgrami(program,GL_LINK_STATUS)==0)throw new AssertionError(glGetProgramInfoLog(program));
            glProgramUniform1ui(program,glGetUniformLocation(program,"uTileMeta"),ModelMergeProductionFixture.CAP*2);
            glProgramUniformMatrix4fv(program,glGetUniformLocation(program,"uTileView"),false,new org.joml.Matrix4f().get(new float[16]));
        }
        void apply(ModelMergeProductionFixture f){
            glUseProgram(program);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,f.buffers[1]);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,f.buffers[3]);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,2,order);
            glDispatchCompute(dispatchGroups,1,1);
            glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
            glBindTextureUnit(13,view);
        }
        void verify(ModelMergeProductionFixture f){
            int n=f.order[ModelMergeProductionFixture.CAP*4];
            int[] data=new int[n*2];
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            glGetNamedBufferSubData(order,0,data);
            boolean[] seen=new boolean[n];
            for(int i=0;i<n;i++){
                int source=n-1-(data[i*2+1]>>>2);
                if(source<0||source>=n||seen[source]||source/group!=i/group||
                        data[2*i]!=f.order[2*source]||data[2*i+1]!=f.order[2*source+1])
                    throw new AssertionError("Invalid body permutation "+i);
                seen[source]=true;
            }
        }
        public void close(){glDeleteTextures(view);glDeleteBuffers(order);glDeleteProgram(program);}
    }
    record Mode(String name,int[] programs,int pre,Tiles tiles){
        void draw(ModelMergeProductionFixture f,GhostDepthSnapshot snapshot){
            if(pre!=0){
                glColorMask(false,false,false,false);
                StormFragmentProbe.draw(f,pre,0);
                glColorMask(true,true,true,true);
                glDepthFunc(GL_EQUAL);
            }
            if(tiles!=null)tiles.apply(f);
            StormFragmentProbe.draw(f,programs[0],0);
            if(tiles!=null)glBindTextureUnit(13,f.textures[3]);
            if(pre!=0)glDepthFunc(GL_LESS);
            StormFragmentProbe.draw(f,programs[1],1);
            if(snapshot!=null){
                int depth=snapshot.capture();
                if(depth==0)throw new AssertionError();
                glBindTextureUnit(StormP1Probe.UNIT,depth);
            }
            StormFragmentProbe.draw(f,programs[2],2);
        }
    }
    static void run(Path root,ModelMergeProductionFixture f,ModelMergeGpuValidation.Target t,
                    List<Stages> stages,AlphaTest alpha,String label,boolean exact,String contract)throws Exception{
        boolean p2=Boolean.getBoolean("cmi.storm.p2");
        boolean supported=exact&&StormMaterialInputs.supported(contract);
        if(!p2&&!supported)throw new IllegalArgumentException(contract);
        var guard=f.order[ModelMergeProductionFixture.CAP*4]>=32768?GhostDepthShader.prepare(stages.get(2)):null;
        glTextureParameteri(t.depth,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        var rows=new ArrayList<String>();rows.add("sample,mode,ns");
        var modes=new ArrayList<Mode>();
        int[] q=new int[2];glGenQueries(q);
        var ids=new HashSet<Integer>();
        String sweep=System.getProperty("cmi.storm.tiles");
        if(sweep!=null&&!p2)throw new IllegalArgumentException("Tiles require P2");
        boolean screen="grid".equals(sweep);
        var candidates=new ArrayList<Tiles>();
        boolean tile=sweep==null&&p2&&supported&&StormMaterialInputs.tileBodies(contract)
                && f.order[ModelMergeProductionFixture.CAP*4]>=StormMaterialInputs.TILE_MIN_MEMBERS;
        try(var tiles=tile?new Tiles(f,null):null;var snapshot=guard==null?null:new GhostDepthSnapshot()){

            boolean verify=Boolean.getBoolean("cmi.storm.hit");
            for(String name:p2?List.of("base","candidate"):verify?List.of("base","hit"):List.of("base","flat","face","hit")){
                int[] programs=new int[3];
                int pre=0;
                for(int i=0;i<3;i++){
                    var input=i==2&&guard!=null?guard:stages.get(i);
                    boolean candidate=p2&&(sweep!=null||name.equals("candidate"));
                    var s=StormMaterialInputs.prepare(candidate?input:p1Color(input),supported,
                            p2?(candidate||useFlatHit(contract)):name.equals("hit"));
                    if(candidate&&supported){
                        var neutral=StormMaterialInputs.neutralColor(s,contract);
                        if(neutral==s)throw new AssertionError("No neutral color "+contract+" "+i);
                        s=neutral;
                    }
                    if(name.equals("face")||name.equals("flat")){
                        s=new Stages(change(s.vertex(),name),null,null,null,change(s.fragment(),name));
                    }
                    programs[i]=StormP1Probe.link(root,f,s,alpha,name+i,i);
                    ids.add(programs[i]);
                    if(!p2 && !verify && i==0 && (name.equals("base")||name.equals("flat"))){
                        var src=new HashMap<>(ModelMergeGpuValidation.transform(s,alpha,"probe-0"));
                        src.compute(PatchShaderType.FRAGMENT,(k,v)->StormFragmentProbe.variant(v,"cut"));
                        pre=ModelMaterialGpuValidation.link(src,name+"-depth",root);
                        ids.add(pre);f.bind(pre,false);
                        for(String u:List.of("atlasSize","gtextureSize"))
                            glUniform2i(glGetUniformLocation(pre,u),StormFragmentProbe.AW,StormFragmentProbe.AH);
                    }
                }
                modes.add(new Mode(name,programs,0,name.equals("candidate")?tiles:null));
                if(sweep!=null){
                    var specs=new ArrayList<String>();
                    if(screen){
                        for(int group:new int[]{256,512,1024,2048,4096})
                            for(int scale:new int[]{4,16,64})
                                for(String order:List.of("row","z"))specs.add(group+"-"+scale+"-"+order);
                    }else specs.addAll(List.of(sweep.split(",")));
                    for(String spec:specs){
                        Tiles variant=new Tiles(f,spec);
                        candidates.add(variant);
                        modes.add(new Mode("tile-"+spec,programs,0,variant));
                    }
                    break;
                }
                if(pre!=0)modes.add(new Mode(name+"Pre",programs,pre,null));
            }
            var random=new Random(738);
            for(int sample=screen?-2:-8;sample<Integer.getInteger("cmi.draw.samples",32);sample++){
                if(p2 && sample%2!=0)Collections.reverse(modes);
                else Collections.shuffle(modes,random);
                for(var mode:modes){
                    StormFragmentProbe.reset(t);glFinish();
                    glQueryCounter(q[0],GL_TIMESTAMP);
                    mode.draw(f,snapshot);
                    glQueryCounter(q[1],GL_TIMESTAMP);
                    long ns=glGetQueryObjectui64(q[1],GL_QUERY_RESULT)-glGetQueryObjectui64(q[0],GL_QUERY_RESULT);
                    if(sample>=0)rows.add(sample+","+mode.name+","+ns);
                }
            }
            Files.write(root.resolve(label+".csv"),rows);
            if(tiles!=null)tiles.verify(f);
            for(Tiles variant:candidates)variant.verify(f);
            if(screen){StormFragmentProbe.check("tile grid");return;}
            if(verify||p2&&supported&&(sweep==null||label.endsWith("-50000")))verifyAttachments(f,t,modes,snapshot);
            motion(root,f,t,modes,snapshot,label);
            StormFragmentProbe.check("variants");
        }finally{
            candidates.forEach(Tiles::close);
            ids.forEach(org.lwjgl.opengl.GL20C::glDeleteProgram);
            glDeleteQueries(q);
        }
    }
    static void verifyAttachments(ModelMergeProductionFixture f,ModelMergeGpuValidation.Target t,
                                  List<Mode> modes,GhostDepthSnapshot snapshot){
        modes.sort(Comparator.comparing(Mode::name));
        for(int func:new int[]{GL_LESS,GL_LEQUAL}){
            for(int i=0;i<f.order[ModelMergeProductionFixture.CAP*4];i++)f.pool[16*i+11]=i%2==0?.4f:0;
            f.upload(1,f.pool);
            int[][] ref=null;
            for(Mode m:modes){
                StormFragmentProbe.reset(t);glDepthFunc(func);
                m.draw(f,snapshot);
                var data=t.read();
                if(ref==null){ref=data;continue;}
                for(int k=0;k<data.length;k++){
                    if(Arrays.equals(data[k],ref[k]))continue;
                    if(k==8||t.types[k]!=GL_FLOAT)throw new AssertionError("Depth/integer mismatch");
                    float max=0;
                    int count=0;
                    for(int i=0;i<data[k].length;i++){
                        if(data[k][i]==ref[k][i])continue;
                        float delta=Math.abs(Float.intBitsToFloat(data[k][i])-Float.intBitsToFloat(ref[k][i]));
                        if(!Float.isFinite(delta))throw new AssertionError("Nonfinite");
                        if(delta>1f/255)count++;
                        max=Math.max(delta,max);
                    }
                    System.out.println("Attachment check func="+func+" attachment="+k+" max="+max+" above="+count);
                }
            }
        }
        for(int i=0;i<f.order[ModelMergeProductionFixture.CAP*4];i++)f.pool[16*i+11]=0;
        f.upload(1,f.pool);
    }
    // Compare raw outputs. Some packs encode several material fields per channel.
    static void motion(Path root,ModelMergeProductionFixture f,ModelMergeGpuValidation.Target t,
                       List<Mode> modes,GhostDepthSnapshot snapshot,String label)throws Exception{
        modes.sort(Comparator.comparing(Mode::name));
        int pixels=t.w*t.h;
        float[] reference=new float[pixels*4],color=new float[pixels*4];
        float[] depth=new float[pixels],z=new float[pixels];
        float[][] previous=new float[modes.size()][pixels*4];
        var rows=new ArrayList<String>();
        rows.add("frame,mode,covered,depth_diff,above_1_255,above_8_255,max_delta,temporal_above_1_255");
        for(int frame=0;frame<6;frame++){
            for(int i=0;i<f.order[ModelMergeProductionFixture.CAP*4];i++){
                if(frame>0)f.pool[16*i]+=.013f;
                if(frame==3)f.pool[16*i+11]=i%2==0?.4f:0;
            }
            f.upload(1,f.pool);
            for(int j=0;j<modes.size();j++){
                Mode m=modes.get(j);
                StormFragmentProbe.reset(t);
                m.draw(f,snapshot);
                glGetTextureImage(t.colors[0],0,GL_RGBA,GL_FLOAT,j==0?reference:color);
                glGetTextureImage(t.depth,0,GL_DEPTH_COMPONENT,GL_FLOAT,j==0?depth:z);
                if(j==0)continue;
                int covered=0,depthDiff=0,above=0,large=0,temporal=0;
                float max=0;
                for(int i=0;i<pixels;i++){
                    if(depth[i]<1||z[i]<1)covered++;
                    if(depth[i]!=z[i])depthDiff++;
                    float delta=0,dt=0;
                    for(int c=i*4;c<i*4+4;c++){
                        float d=color[c]-reference[c];
                        if(!Float.isFinite(d))throw new AssertionError("Non-finite output "+m.name);
                        delta=Math.max(delta,Math.abs(d));
                        dt=Math.max(dt,Math.abs(d-previous[j][c]));
                        previous[j][c]=d;
                    }
                    max=Math.max(max,delta);
                    if(delta>1f/255)above++;
                    if(delta>8f/255)large++;
                    if(frame>0&&frame!=3&&dt>1f/255)temporal++;
                }
                rows.add(frame+","+m.name+","+covered+","+depthDiff+","+above+","+large+","+max+","+temporal);
            }
        }
        Files.write(root.resolve(label+"-motion.csv"),rows);
    }
}
