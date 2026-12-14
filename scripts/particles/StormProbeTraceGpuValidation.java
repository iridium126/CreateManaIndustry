import java.nio.file.*;
import java.util.ArrayList;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleBuffers;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.GlSpatialIndex;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberHash;

/** Replay the first native sample in the GL update kernel, including hint validation. */
public final class StormProbeTraceGpuValidation extends ModelPopulationGpuValidation {
    static int image(int slot,int buffer){
        int texture=GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
        GL45.glTextureBuffer(texture,GL30.GL_RGBA32UI,buffer);
        GL42.glBindImageTexture(slot,texture,0,false,0,GL15.GL_READ_WRITE,GL30.GL_RGBA32UI);
        return texture;
    }
    static double[][] positions(java.util.List<String> rows) {
        double[][] samples=new double[48*256][];
        check(rows.size()==samples.length+1,"Expected 48 ticks of 256 members");
        for(String line:rows.subList(1,rows.size())){
            String[] row=line.split(",");
            int index=Integer.parseInt(row[0])*256+Integer.parseInt(row[1]);
            check(samples[index]==null,"Duplicate motion sample");
            samples[index]=new double[]{Double.parseDouble(row[2]),Double.parseDouble(row[3]),Double.parseDouble(row[4])};
        }
        return samples;
    }

    static void compare(String pair,double[][] a,double[][] b){
        double[] errors=new double[a.length];
        for(int i=0;i<errors.length;i++){
            for(int k=0;k<3;k++){
                double d=a[i][k]-b[i][k];
                errors[i]+=d*d;
            }
            errors[i]=Math.sqrt(errors[i]);
        }
        java.util.Arrays.sort(errors);
        double worst=errors[errors.length-1];
        System.out.println(pair+" position P95="+errors[(int)(errors.length*.95)]+" max="+worst);
        check(worst<.05,"Motion diverged in "+pair);
    }

    static void trace() throws Exception {
        int n=256;
        var dir=Path.of(System.getProperty("cmi.benchmark.output","build/benchmarks/storm-probes"));
        var rows=Files.readAllLines(dir.resolve("optix-motion.csv"));
        var lines=new ArrayList<String>();
        lines.add(rows.getFirst());
        var data=bytes(n*64);
        var packet=ParticleEngineGpuValidation.packet(n,0,1,1,0);
        packet.putInt(76,1);
        for(int i=1;i<=n;i++){
            String[] row=rows.get(i).split(",");
            int member=Integer.parseInt(row[1]),at=member*64,b=128+at;
            check(row[0].equals("0"),"Expected initial tick");
            lines.add(rows.get(i));
            particle(data,member,2,0,0,20);
            float seed=StormMemberHash.memberSeed(19,member);
            data.putFloat(at+12,member+1).putFloat(at+56,seed);
            packet.putFloat(b+28,6).putFloat(b+36,seed).putInt(b+40,2);
            for(int k=0;k<3;k++){
                float x=Float.parseFloat(row[2+k])+(k==1?64:0),v=Float.parseFloat(row[5+k]);
                data.putFloat(at+k*4,x).putFloat(at+16+k*4,v);
                packet.putFloat(b+k*4,x).putFloat(b+16+k*4,v).putFloat(b+48+k*4,v);
            }
        }
        int update=compile("update.comp");
        try(var q=new Fixture(n,n,n);var index=new GlSpatialIndex(n,0,source("spatial/bvh.comp"))){
            int input=q.alloc(packet),hints=q.alloc(bytes(packet.capacity())),motion=q.alloc(bytes(n*64)),meta=q.alloc(bytes(n*16));
            int output=q.alloc(bytes(n*64)),damage=q.alloc(bytes(16)),map=q.alloc(bytes(n*4)),corrections=q.alloc(bytes(n*32));
            int players=q.alloc(bytes(32).putFloat(4,65)),grid=q.alloc(bytes((ParticleBuffers.GRID_TABLE+n)*4));
            int[] textures={image(4,motion),image(5,meta),image(6,hints)};
            var h=headers();
            int base=2*ParticleBuffers.VEC4_PER_EMITTER*16;
            h.putFloat(base+18*16+4,2).putFloat(base+18*16+12,6).putFloat(base+19*16+4,64);
            put(q.emit,h);put(q.previous,bytes(16).putInt(0,n));
            ui(update,"uCapacity",n);ui(update,"uKillEmit",-1);f(update,"uDt",.05f);f(update,"uStormOmegaNow",1);
            GL41.glProgramUniform1i(update,GL20.glGetUniformLocation(update,"uPlayerCount"),1);
            bool(update,"uSpatialEnabled",true);bool(update,"uSpatialHintsEnabled",true);
            ui(update,"uSpatialHintMembers",n);gen(update,"uSpatialNonce",1);
            gen(update,"uSpatialEpoch",91);gen(update,"uSpatialScene",91);
            for(int i=1;i<48;i++){
                packet.putLong(24,i).putLong(32,i+1);
                put(input,packet);
                index.queryRange(input,hints,1,91,i,91,1,0,0,64,0,n,0);
                put(q.pool,data);put(q.counter,bytes(16));
                bind(0,q.pool);bind(1,output);bind(3,q.counter);bind(5,q.emit);bind(13,grid);
                bind(14,q.previous);bind(16,damage);bind(18,players);bind(19,corrections);bind(21,map);
                gen(update,"uSpatialTick",i+1);f(update,"uStormRotPhase",i*.05f);f(update,"uTimeSec",1+i*.05f);
                dispatch(update,n/64);
                check(read(q.counter,16).getInt(0)==n,"Population lost");
                data=read(output,n*64);
                packet.put(128,read(motion,n*64),0,n*64);
                for(int m=0;m<n;m++){
                    int at=m*64;
                    lines.add(i+","+((int)data.getFloat(at+12)-1)+","+data.getFloat(at)+","+(data.getFloat(at+4)-64)+","+
                            data.getFloat(at+8)+","+data.getFloat(at+16)+","+data.getFloat(at+20)+","+data.getFloat(at+24));
                }
            }
            GL11.glDeleteTextures(textures);
            Files.write(dir.resolve("gl-motion.csv"),lines);
            var gl=positions(lines);
            var optix=positions(rows);
            compare("GL/OptiX",gl,optix);
            if(Files.exists(dir.resolve("dxr-motion.csv"))){
                var dxr=positions(Files.readAllLines(dir.resolve("dxr-motion.csv")));
                compare("GL/DXR",gl,dxr);
                compare("OptiX/DXR",optix,dxr);
            }
        } finally {deleteProgram(update);}
    }
    public static void main(String[] args)throws Exception{
        long window=GpuValidationSupport.open("Storm motion replay");
        try{trace();}finally{GpuValidationSupport.close(window);}
    }
}
