import com.iridium126.createmanaindustry.client.particles.shaderpack.*;
import net.irisshaders.iris.gl.blending.AlphaTest;
import java.nio.file.*;
import java.util.*;
import static org.lwjgl.opengl.GL45C.*;

/** P0 versus P1 with identical Ghost policy and unchanged pack alpha/blend rules. */
final class StormP1Probe {
    static final int UNIT=28;
    static int link(Path root,ModelMergeProductionFixture f,ModelShaderOptimization.Stages stage,
                            AlphaTest alpha,String name,int i)throws Exception{
        int p=ModelMaterialGpuValidation.link(ModelMergeGpuValidation.transform(stage,alpha,"probe-"+i),name,root);
        f.bind(p,i==1);
        for(String u:List.of("atlasSize","gtextureSize"))
            glUniform2i(glGetUniformLocation(p,u), StormFragmentProbe.AW, StormFragmentProbe.AH);
        glUniform1i(glGetUniformLocation(p,GhostDepthShader.SAMPLER),UNIT);
        glUniform1i(glGetUniformLocation(p,"cmi_GhostCull"),1);
        return p;
    }
    static void draw(ModelMergeProductionFixture f,int[] program,GhostDepthSnapshot snapshot,int[] q){
        if(q!=null)glQueryCounter(q[0],GL_TIMESTAMP);
        for(int i=0;i<3;i++){
            if(i==2&&snapshot!=null){
                int depth=snapshot.capture();
                if(depth==0)throw new AssertionError("Ghost depth missing");
                glBindTextureUnit(UNIT,depth);
            }
            StormFragmentProbe.draw(f,program[i],i);
            if(q!=null)glQueryCounter(q[i+1],GL_TIMESTAMP);
        }
    }
    static void run(Path root,ModelMergeProductionFixture f,ModelMergeGpuValidation.Target t,int[] original,
                    List<ModelShaderOptimization.Stages> stages,AlphaTest alpha,String label,boolean exact,String contract)throws Exception{
        if(Boolean.getBoolean("cmi.storm.variants")){
            StormVariantProbe.run(root,f,t,stages,alpha,label,exact,contract);
            return;
        }
        var rows=new ArrayList<String>();rows.add("sample,mode,body_ns,carrier_ns,ghost_ns");
        var guard=f.order[ModelMergeProductionFixture.CAP*4]>=32768?GhostDepthShader.prepare(stages.get(2)):null;
        glTextureParameteri(t.depth,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        int[] base=original.clone(),candidate=original.clone(),q=new int[4];
        glGenQueries(q);
        try(var snapshot=guard==null?null:new GhostDepthSnapshot()){
            for(int i=0;i<3;i++){
                var input=stages.get(i);
                if(i==2&&guard!=null)base[i]=link(root,f,guard,alpha,"p0-guard",i);
                if(i==2&&guard!=null)input=guard;
                var plan=StormMaterialInputs.prepare(input,exact && StormMaterialInputs.supported(contract));
                if(plan==input)candidate[i]=base[i];
                else candidate[i]=link(root,f,plan,alpha,"p1-"+i,i);
            }
            boolean changed=!Arrays.equals(base,candidate);
            System.out.println("P1 "+root+" "+label+" applied="+changed);
            if(changed){
                // Also cover the non-guarded path below the Ghost threshold.
                if(guard!=null){
                    var nativePlan=StormMaterialInputs.prepare(stages.get(2),exact && StormMaterialInputs.supported(contract));
                    int ghost=link(root,f,nativePlan,alpha,"p1-native",2);
                    try{
                        int[] plain={candidate[0],candidate[1],ghost};
                        StormFragmentProbe.reset(t);
                        draw(f,original,null,null);
                        var reference=t.read();
                        StormFragmentProbe.reset(t);
                        draw(f,plain,null,null);
                        ModelMergeGpuValidation.compare(reference,t.read(),t,label+" original Ghost");
                    }finally{glDeleteProgram(ghost);}
                }
                for(int func:new int[]{GL_LESS,GL_LEQUAL}){
                    boolean hurt=func==GL_LEQUAL;
                    if(hurt){
                        for(int i=0;i<f.order[ModelMergeProductionFixture.CAP*4];i++)f.pool[i*16+11]=i%2==0?.4f:0;
                        f.upload(1,f.pool);
                    }
                    StormFragmentProbe.reset(t);glDepthFunc(func);
                    draw(f,base,snapshot,null);
                    var reference=t.read();
                    StormFragmentProbe.reset(t);glDepthFunc(func);
                    draw(f,candidate,snapshot,null);
                    ModelMergeGpuValidation.compare(reference,t.read(),t,label+" "+func);
                    if(hurt){
                        for(int i=0;i<f.order[ModelMergeProductionFixture.CAP*4];i++)f.pool[i*16+11]=0;
                        f.upload(1,f.pool);
                    }
                }
            }
            var random=new Random(543);
            int samples=Integer.getInteger("cmi.draw.samples",36);
            boolean first=false;
            for(int i=-10;i<samples;i++){
                first=i%2==0?random.nextBoolean():!first;
                for(boolean use:new boolean[]{first,!first}){
                    StormFragmentProbe.reset(t);
                    glFinish(); // Clear work must not overlap either timed draw.
                    draw(f,use?candidate:base,snapshot,q);
                    long a=glGetQueryObjectui64(q[0],GL_QUERY_RESULT),b=glGetQueryObjectui64(q[1],GL_QUERY_RESULT),
                         c=glGetQueryObjectui64(q[2],GL_QUERY_RESULT),d=glGetQueryObjectui64(q[3],GL_QUERY_RESULT);
                    if(i>=0)rows.add(i+","+(use?"candidate":"base")+","+(b-a)+","+(c-b)+","+(d-c));
                }
            }
            StormFragmentProbe.check("P1");
            Files.write(root.resolve(label+".csv"),rows);
            Files.writeString(root.resolve(label+"-applied.txt"),Boolean.toString(changed));
        }finally{
            glDeleteQueries(q);
            for(int i=0;i<3;i++){
                if(candidate[i]!=base[i]&&candidate[i]!=original[i])glDeleteProgram(candidate[i]);
                if(base[i]!=original[i])glDeleteProgram(base[i]);
            }
        }
    }
}
