import java.nio.ByteBuffer;
import java.util.Arrays;
import org.lwjgl.opengl.*;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.GlSpatialIndex;

/** Exercise the production GL index against independent double-precision geometry. */
public final class StormProbeGpuValidation {
    static void cycle() {
        int members=257, terrain=19;
        var data=ParticleEngineGpuValidation.geometryPacket(members,terrain);
        int input=ParticleEngineGpuValidation.buffer(data);
        int output=ParticleEngineGpuValidation.buffer(ParticleEngineGpuValidation.bytes(data.capacity()));
        double[] difference=new double[members*3];
        try(var index=new GlSpatialIndex(members,terrain,ParticleEngineGpuValidation.source("spatial/bvh.comp"))){
            for(int probes:new int[]{1,2,4})for(int tick=7;tick<13;tick++){
                data.putLong(24,tick).putLong(32,tick+1).putInt(76,probes);
                GL45.glNamedBufferSubData(input,0,data);
                index.queryRange(input,output,1,91,tick,91,probes,0,0,0,0,members,terrain);
                var result=ParticleEngineGpuValidation.read(output,data.capacity());
                ParticleEngineGpuValidation.checkGeometry(data,result,members,terrain,probes,"GL tick="+tick);
                if(probes!=4)for(int i=0;i<members;i++)for(int k=0;k<3;k++)
                    difference[3*i+k]+=(probes==1?1:-1)*result.getFloat(128+i*64+k*4);
            }
            double worst=Arrays.stream(difference).map(Math::abs).max().orElseThrow();
            ParticleEngineGpuValidation.check(worst<1e-5,"Staggered cycle drift="+worst);
            System.out.println("Six-tick maximum component difference="+worst);

            // Move leaves through their original Morton cells and exercise invalid -> live.
            data.putInt(76,1);
            for(int tick=13;tick<22;tick++){
                data.putLong(24,tick).putLong(32,tick+1);
                for(int i=0;i<members;i++){
                    int at=128+64*i;
                    for(int k=at;k<at+12;k+=4)
                        data.putFloat(k,data.getFloat(k)+.1f*data.getFloat(k+16));
                }
                data.putInt(160,tick==16?-1:0);
                GL45.glNamedBufferSubData(input,0,data);
                index.queryRange(input,output,1,91,tick,91,1,0,0,0,0,members,terrain);
                var result=ParticleEngineGpuValidation.read(output,data.capacity());
                if(tick==16)ParticleEngineGpuValidation.check(result.getInt(44)==2,"Malformed refit row");
                else ParticleEngineGpuValidation.checkGeometry(data,result,members,terrain,1,"Moving GL tick="+tick);
            }
        } finally {GL15.glDeleteBuffers(input);GL15.glDeleteBuffers(output);}
    }

    static void measure(int n, int probes, String source) {
        ByteBuffer data=ParticleEngineGpuValidation.packet(n,0,1,7,0);
        data.putInt(76,probes);
        for(int i=0;i<n;i++){
            int at=128+64*i;
            data.putFloat(at,((i&63)-32)*.8f).putFloat(at+4,(((i>>6)&63)-32)*.8f).putFloat(at+8,(i>>12)*.8f);
        }
        int input=ParticleEngineGpuValidation.buffer(data),output=ParticleEngineGpuValidation.buffer(ParticleEngineGpuValidation.bytes(data.capacity()));
        int timer=GL15.glGenQueries();
        try(var index=new GlSpatialIndex(n,0,source)){
            double[] times=new double[60];
            for(int i=-20;i<times.length;i++){
                int tick=i+27;
                data.putLong(24,tick).putLong(32,tick+1);
                GL45.glNamedBufferSubData(input,0,data.slice(0,128));
                GL15.glBeginQuery(GL33.GL_TIME_ELAPSED,timer);
                index.queryRange(input,output,1,91,tick,91,probes,0,0,0,0,n,0);
                GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                double ms=GL33.glGetQueryObjectui64(timer,GL15.GL_QUERY_RESULT)/1e6;
                if(i>=0)times[i]=ms;
            }
            Arrays.sort(times);
            var result=ParticleEngineGpuValidation.read(output,192);
            ParticleEngineGpuValidation.check(result.getInt(44)==0&&result.getInt(72)==1&&result.getFloat(128)<0,"Benchmark missed obstacle");
            System.out.println("GL members="+n+" probes="+probes+" P50="+times[29]+" P95="+times[56]+" meanMs="+Arrays.stream(times).average().orElseThrow());
        } finally {GL15.glDeleteQueries(timer);GL15.glDeleteBuffers(input);GL15.glDeleteBuffers(output);}
    }

    public static void main(String[] args)throws Exception{
        long window=GpuValidationSupport.open("Storm motion probes");
        try {
            cycle();
            var source=ParticleEngineGpuValidation.source("spatial/bvh.comp");
            for(int n:new int[]{8192,32768,65536,131072}){
                measure(n,2,source);
                measure(n,1,source);
            }
            ParticleEngineGpuValidation.check(GL11.glGetError()==0,"GL error");
        } finally {GpuValidationSupport.close(window);}
    }
}
