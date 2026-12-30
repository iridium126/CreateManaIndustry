import com.iridium126.createmanaindustry.client.particles.engine.ParticleAtlasLayout;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ModelShaderOptimization;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import org.lwjgl.opengl.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import static org.lwjgl.opengl.GL45C.*;

/** Diagnostic only. Shader substitutions are never installed into a client pipeline. */
final class StormFragmentProbe {
    static final int W=1920,H=1080;
    static final String[] SEG={"body","carrier","ghost"};
    static final int AW=ParticleAtlasLayout.ALLAY_WIDTH,AH=ParticleAtlasLayout.ALLAY_HEIGHT;
    static final int MIPS=ParticleAtlasLayout.ALLAY_MAX_MIP;

    static void atlas(int texture)throws Exception{
        var data=org.lwjgl.BufferUtils.createByteBuffer(AW*AH*4);
        String[] names={"allay_0","sword_wooden","sword_stone","sword_golden","sword_iron","sword_diamond","sword_netherite","allay_lod1_body"};
        for(int i=0;i<names.length;i++){
            var r=ParticleAtlasLayout.model(i);
            var img=javax.imageio.ImageIO.read(Path.of("src/main/resources/assets/createmanaindustry/textures/particle/"+names[i]+".png").toFile());
            for(int y=0;y<r.height();y++)for(int x=0;x<r.width();x++){
                int c=img.getRGB(x,y),at=((r.y()+y)*AW+r.x()+x)*4;
                data.put(at,(byte)(c>>16)).put(at+1,(byte)(c>>8)).put(at+2,(byte)c).put(at+3,(byte)(c>>24));
            }
        }
        glBindTexture(GL_TEXTURE_2D,texture);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,AW,AH,0,GL_RGBA,GL_UNSIGNED_BYTE,data);
        glTextureParameteri(texture,GL_TEXTURE_MAX_LEVEL,MIPS);
        glGenerateTextureMipmap(texture);
        if(Boolean.getBoolean("cmi.storm.ghost")){
            // Compare the complete atlas and every alpha byte to the independent reference.
            weighted(texture);
            var expected=new java.nio.ByteBuffer[MIPS+1];
            for(int level=0;level<=MIPS;level++){
                expected[level]=org.lwjgl.BufferUtils.createByteBuffer((AW>>level)*(AH>>level)*4);
                glGetTextureImage(texture,level,GL_RGBA,GL_UNSIGNED_BYTE,expected[level]);
            }
            glGenerateTextureMipmap(texture);
            com.iridium126.createmanaindustry.client.particles.engine.AllayMipmaps.generate(texture,data);
            for(int level=0;level<=MIPS;level++){
                var actual=org.lwjgl.BufferUtils.createByteBuffer(expected[level].capacity());
                glGetTextureImage(texture,level,GL_RGBA,GL_UNSIGNED_BYTE,actual);
                if(!expected[level].equals(actual))throw new AssertionError("Allay mip mismatch "+level);
            }
            check("allay mip chain");
        }
    }

    // Preserve all discard control flow and output alpha. Let driver DCE remove unused RGB work.
    static String variant(String s,String mode){
        if(mode.equals("shadow")||mode.equals("light")){
            String result=mode.equals("shadow")?s
                .replaceAll("(?m)^shadowMult \\*= GetShadow\\(.*?;","shadowMult *= vec3(1.0);")
                .replaceAll("(?m)^shadow = GetShadow\\(.*?;","shadow = vec3(1.0);")
                .replaceAll("(?m)^computeShadow\\(shadow,.*?;","shadow = vec3(1.0);")
                :s.replaceAll("(?m)^(DoLighting|GetLighting|gbuffersLighting)\\(.*?;","");
            if(result.equals(s))throw new IllegalArgumentException("Missing "+mode+" hook");
            return result;
        }
        if(!Set.of("alpha","flat","tex","cut").contains(mode))return s;
        var m=Pattern.compile("layout\\s*\\(location\\s*=\\s*(\\d+)\\)\\s*out vec4 (\\w+);").matcher(s);
        StringBuilder writes=new StringBuilder();
        while(m.find()){
            boolean keepAlpha=m.group(1).equals("0")&&(mode.equals("alpha")||mode.equals("tex"));
            writes.append(m.group(2)).append(keepAlpha?".rgb=vec3(1.0);\n":"=vec4(1.0);\n");
        }
        if(writes.isEmpty()||!s.contains("void main()"))throw new IllegalArgumentException("Unrecognized outputs");
        String prefix=mode.equals("flat")?"":"probeOriginal();\n";
        if(mode.equals("tex")){
            String tex=s.contains("DoLighting(")?"texture(tex,texCoord)*glColor":"texture(gtexture,texCoord)*color";
            prefix="iris_FragData0="+tex+";\nif(!(iris_FragData0.a>iris_currentAlphaTest)) discard;\n";
        }
        return s.replace("void main()","void probeOriginal()")+"\nvoid main(){\n"+prefix+writes+"}\n";
    }

    static void draw(ModelMergeProductionFixture f,int p,int i){
        glDisable(GL_BLEND);
        f.use(p,i==1);
        ModelMergeGpuValidation.integer(p,"cmi_SegmentMode",(i+1)%3);
        if(i==2){
            glEnablei(GL_BLEND,0);
            glBlendFuncSeparatei(0,GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA,GL_ONE,GL_ONE_MINUS_SRC_ALPHA);
        }
        int start=i==0?0:i==1?f.body:f.opaque;
        int end=i==0?f.body:i==1?f.opaque:f.indices;
        glDrawElementsInstanced(GL_TRIANGLES,end-start,GL_UNSIGNED_INT,start*4L,i==1?f.carrierCount:f.order[ModelMergeProductionFixture.CAP*4]);
    }
    static void reset(ModelMergeGpuValidation.Target t){
        t.clear(0);
        glEnable(GL_DEPTH_TEST);glDepthFunc(GL_LESS);glEnable(GL_CULL_FACE);
    }
    static long query(int type,Runnable draw){
        int q=glGenQueries();
        glBeginQuery(type,q);draw.run();glEndQuery(type);
        long n=glGetQueryObjectui64(q,GL_QUERY_RESULT);
        glDeleteQueries(q);
        return n;
    }
    static void check(String stage){
        int e=glGetError();
        if(e!=0)throw new AssertionError(stage+" GL "+Integer.toHexString(e));
    }
    static void filter(int atlas,String mode,int segment){
        boolean off=mode.equals("base")||mode.equals("ghostBase")&&segment==2;
        glTextureParameteri(atlas,GL_TEXTURE_MIN_FILTER,off?GL_NEAREST:GL_NEAREST_MIPMAP_LINEAR);
    }

    static void counters(ModelMergeProductionFixture f,ModelMergeGpuValidation.Target t,int[] p,
                         String scene,String mode,List<String> rows){
        float[] last=new float[W*H],depth=new float[W*H];
        Arrays.fill(last,1f);
        reset(t);
        for(int i=0;i<3;i++){
            int j=i;
            filter(f.inputs.atlas,mode,i);
            int inv=glGenQueries();
            int type=ARBPipelineStatisticsQuery.GL_FRAGMENT_SHADER_INVOCATIONS_ARB;
            glBeginQuery(type,inv);
            long passed=query(GL_SAMPLES_PASSED,()->draw(f,p[j],j));
            glEndQuery(type);
            long calls=glGetQueryObjectui64(inv,GL_QUERY_RESULT);glDeleteQueries(inv);
            glReadPixels(0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
            int unique=0;
            for(int k=0;k<depth.length;k++)if(depth[k]!=last[k])unique++;
            System.arraycopy(depth,0,last,0,depth.length);
            // Alpha-surviving raster samples irrespective of earlier occlusion.
            glDepthMask(false);glDepthFunc(GL_ALWAYS);glColorMask(false,false,false,false);
            long survivors=query(GL_SAMPLES_PASSED,()->draw(f,p[j],j));
            glDepthMask(true);glDepthFunc(GL_LESS);glColorMask(true,true,true,true);
            if(unique>passed||passed>survivors||calls==0)throw new AssertionError("Counters "+unique+"/"+passed+"/"+survivors+"/"+calls);
            rows.add(scene+","+mode+","+SEG[i]+","+calls+","+survivors+","+passed+","+unique);
        }
        int union=0;
        for(float z:depth)if(z<1)union++;
        rows.add(scene+","+mode+",union,,,,"+union);
        check("counters");
    }

    // Keep the driver's alpha chain byte-identical; change RGB only in the 32x32 allay tile.
    static void weighted(int atlas){
        var base=org.lwjgl.BufferUtils.createByteBuffer(AW*AH*4);
        glGetTextureImage(atlas,0,GL_RGBA,GL_UNSIGNED_BYTE,base);
        for(int level=1;level<=MIPS;level++){
            int step=1<<level,w=AW/step,h=AH/step;
            var mip=org.lwjgl.BufferUtils.createByteBuffer(w*h*4);
            glGetTextureImage(atlas,level,GL_RGBA,GL_UNSIGNED_BYTE,mip);
            for(int y=0;y<32/step;y++)for(int x=0;x<32/step;x++){
                int a=0;int[] rgb=new int[3];
                for(int j=0;j<step;j++)for(int i=0;i<step;i++){
                    int at=((y*step+j)*AW+x*step+i)*4,alpha=base.get(at+3)&255;
                    a+=alpha;
                    for(int k=0;k<3;k++)rgb[k]+=alpha*(base.get(at+k)&255);
                }
                if(a>0)for(int k=0;k<3;k++)mip.put((y*w+x)*4+k,(byte)((rgb[k]+a/2)/a));
            }
            glTextureSubImage2D(atlas,level,0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,mip);
        }
    }

    // Only use on a pack with a verified straight RGBA location 0.
    static void brightness(ModelMergeProductionFixture f,ModelMergeGpuValidation.Target t,int[] p,
                           String scene,List<String> rows){
        int atlas=f.inputs.atlas;
        float[] pixels=new float[W*H*4];
        for(String mode:List.of("native","base","weighted")){
            reset(t);
            filter(atlas,"native",0);
            draw(f,p[0],0);draw(f,p[1],1);
            glClearBufferfv(GL_COLOR,0,new float[4]);
            filter(atlas,mode,2);
            if(mode.equals("weighted"))weighted(atlas);
            draw(f,p[2],2);
            glReadBuffer(GL_COLOR_ATTACHMENT0);
            glReadPixels(0,0,W,H,GL_RGBA,GL_FLOAT,pixels);
            double y=0,a=0;int n=0;
            for(int i=0;i<pixels.length;i+=4)if(pixels[i+3]>0){
                n++;a+=pixels[i+3];
                y+=.2126*pixels[i]+.7152*pixels[i+1]+.0722*pixels[i+2];
            }
            rows.add(scene+","+mode+","+n+","+a+","+y+","+y/a);
        }
        glGenerateTextureMipmap(atlas);
        check("mip replay");
    }

    static void run(String pack,Path root,ModelMergeGpuValidation.Inputs inputs,ModelShaderOptimization.Stages raw,
                    AlphaTest alpha,int id,boolean exact,String contract)throws Exception{
        if(!GL.getCapabilities().GL_ARB_pipeline_statistics_query)throw new IllegalStateException("Pipeline statistics unavailable");
        atlas(inputs.atlas);
        var body=ModelShaderOptimization.prepare(raw,id,AW,AH).stages();
        var carrier=ModelShaderOptimization.prepare(raw,0,AW,AH).stages();
        var guarded=ModelShaderOptimization.prepareFeatherBranches(body,exact).stages();
        var stages=List.of(guarded,carrier.equals(body)?guarded:carrier,body);
        var programs=new LinkedHashMap<String,int[]>();
        var mips=new ArrayList<String>();mips.add("scene,mode,pixels,alpha_sum,weighted_rgb_sum,rgb_per_alpha");
        var times=new ArrayList<String>();times.add("scene,mode,sample,body_us,carrier_us,ghost_us");
        var counts=new ArrayList<String>();counts.add("scene,mode,segment,invocations,alpha_pass,depth_pass,unique");
        System.out.println("Fragment probe "+pack+" "+root+" "+glGetString(GL_RENDERER));
        try(var f=new ModelMergeProductionFixture(inputs,id)){
            f.workload=1;
            var modes=new ArrayList<>(List.of("native","alpha","cut","flat"));
            if(raw.fragment().matches("(?s).*\\b(DoLighting|GetLighting|gbuffersLighting)\\s*\\(.*"))modes.addAll(List.of("shadow","light","tex"));
            if(Boolean.getBoolean("cmi.storm.ghost"))modes=new ArrayList<>(List.of("native"));
            for(String mode:modes){
                int[] p=new int[3];programs.put(mode,p);
                for(int i=0;i<3;i++){
                    var src=new HashMap<>(ModelMergeGpuValidation.transform(stages.get(i),alpha,"probe-"+i));
                    src.compute(PatchShaderType.FRAGMENT,(k,s)->variant(s,mode));
                    p[i]=ModelMaterialGpuValidation.link(src,mode+"-"+i,root);
                }
            }
            check("compile");
            int[] original=programs.get("native");
            try(var t=new ModelMergeGpuValidation.Target(original[0],W,H)){
                int[] stamps=new int[4];glGenQueries(stamps);
                modes.addAll(List.of("aa","ghostBase","base"));
                String[] countsToTest=System.getProperty("cmi.storm.counts","50000").split(",");
                boolean tiles=System.getProperty("cmi.storm.tiles")!=null;
                if(countsToTest.length>1&&!tiles&&(!Boolean.getBoolean("cmi.storm.ghost")||Boolean.getBoolean("cmi.storm.p1")))
                    throw new IllegalArgumentException("Count sweep requires stormTiles or standalone stormGhost");
                for(String count:countsToTest)for(int scene=0;scene<=1;scene++){
                    int N=Integer.parseInt(count);
                    if(N<1||N>ModelMergeProductionFixture.CAP)throw new IllegalArgumentException(count);
                    String label=scene==0?"spread":"dense";
                    f.prepare(N,scene,0,5);
                    f.header[22]=f.header[23]=.30f;
                    f.header[72]=1;
                    Arrays.fill(f.header,32,36,1);
                    var layout=new Random(761);
                    for(int i=0;i<N;i++){
                        float d=35+50f*i/N, radius=d*(scene==0?.64f:.24f);
                        f.pool[i*16]=(layout.nextFloat()*2-1)*radius*W/H;
                        f.pool[i*16+1]=(layout.nextFloat()*2-1)*radius;
                        f.pool[i*16+2]=-d;
                        f.pool[i*16+3]=i+1;
                    }
                    f.upload(1,f.pool);f.upload(2,f.header);
                    // Fixture generates near to far. The live sorted stream is far to near.
                    for(int i=0;i<N;i++){
                        f.order[i*2]=(N-1-i)<<9;f.order[i*2+1]=(N-1-i)<<2;
                    }
                    f.upload(3,f.order);
                    for(var p:programs.values())for(int i=0;i<3;i++){
                        f.bind(p[i],i==1);
                        for(String u:List.of("atlasSize","gtextureSize"))glUniform2i(glGetUniformLocation(p[i],u),AW,AH);
                    }
                    check("bind");
                    if(Boolean.getBoolean("cmi.storm.ghost")){
                        if(Boolean.getBoolean("cmi.storm.p1")){
                            StormP1Probe.run(root,f,t,original,stages,alpha,tiles?label+"-"+N:label,exact,contract);
                            continue;
                        }
                        StormGhostProbe.run(root,f,t,original,body,alpha,countsToTest.length>1?label+"-"+N:label);
                        continue;
                    }
                    for(String mode:modes)if(!mode.equals("aa"))counters(f,t,programs.getOrDefault(mode,original),label,mode,counts);
                    Files.write(root.resolve("counters.csv"),counts);
                    var random=new Random(42);
                    for(int sample=-12;sample<Integer.getInteger("cmi.draw.samples",36);sample++){
                        Collections.shuffle(modes,random);
                        for(String mode:modes){
                            int[] p=programs.getOrDefault(mode,original);
                            reset(t);
                            glQueryCounter(stamps[0],GL_TIMESTAMP);
                            for(int i=0;i<3;i++){
                                filter(inputs.atlas,mode,i);
                                draw(f,p[i],i);
                                glQueryCounter(stamps[i+1],GL_TIMESTAMP);
                            }
                            long[] ts=Arrays.stream(stamps).mapToLong(q->glGetQueryObjectui64(q,GL_QUERY_RESULT)).toArray();
                            if(sample>=0)times.add(String.format(Locale.ROOT,"%s,%s,%d,%.3f,%.3f,%.3f",label,mode,sample,
                                (ts[1]-ts[0])/1e3,(ts[2]-ts[1])/1e3,(ts[3]-ts[2])/1e3));
                        }
                    }
                    check("time");Files.write(root.resolve("times.csv"),times);
                    if(raw.fragment().contains("DoLighting(")||raw.fragment().contains("GetLighting(")||raw.fragment().contains("gbuffersLighting(")){
                        brightness(f,t,original,label,mips);
                        Files.write(root.resolve("mips.csv"),mips);
                    }
                }
                glDeleteQueries(stamps);
            }
        }finally{
            glUseProgram(0);
            for(int[] p:programs.values())for(int pid:p)if(pid!=0)glDeleteProgram(pid);
        }
    }
}
