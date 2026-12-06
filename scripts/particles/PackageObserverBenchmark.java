import com.iridium126.createmanaindustry.content.logistics.gpupackage.*;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.network.ClientboundPackageObserverPacket;
import io.netty.buffer.Unpooled;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/** Production observer feed and packet codec only. Draining every batch is a fixture design;
 * this does not measure the tick budget, networking or client GPU application. */
public final class PackageObserverBenchmark {
    private static final PackageRegion REGION=new PackageRegion(0,0,0);
    private static final ResourceLocation DIM=ResourceLocation.parse("minecraft:overworld"),MODEL=ResourceLocation.parse("create:cardboard_package_10x8");
    private static volatile long sink;
    private static PackageDeltaCodec.Quantized state(int index,int wave) {
        return new PackageDeltaCodec.Quantized((index%60)*4096+wave,20000,9000,(short)1024,(short)0,(short)0,(short)0,0);
    }
    private static final class Scenario implements AutoCloseable {
        final int count,dirty;
        final PackageObserverFeed<ClientboundPackageObserverPacket.Visual> feed=new PackageObserverFeed<>();
        final PackageObserverFeed.Cursor cursor;
        long tick, nextSequence;
        final RegistryFriendlyByteBuf bytes=new RegistryFriendlyByteBuf(Unpooled.buffer(24576),RegistryAccess.EMPTY);
        final ArrayList<PackageDeltaCodec.Entry> changes=new ArrayList<>(PackageDeltaCodec.MAX_ENTRIES);
        final PackageDeltaCodec.Quantized[] resolved=new PackageDeltaCodec.Quantized[PackageDeltaCodec.MAX_ENTRIES];
        long lastWire,lastBatches,baselineWire,baselineCpu;
        int lastBaselines,lastChanges,decodedFirstX;
        Scenario(int count,int dirty) {
            this.count=count;this.dirty=dirty;
            for(int i=0;i<count;i++)feed.activate(new PackageObserverFeed.Member<>(i,new PackageLease.Identity(i+1L,1),1,2,state(i,0),
                    new ClientboundPackageObserverPacket.Visual(i,new UUID(100,i),MODEL,1,.75f)));
            cursor=feed.subscribe(10);long started=System.nanoTime();drain();baselineCpu=System.nanoTime()-started;baselineWire=lastWire;
            if(lastBaselines!=count||!cursor.complete())throw new AssertionError("Incomplete initial wire baseline");
        }
        long accept(int wave) {
            long started=System.nanoTime();changes.clear();tick++;
            for(int i=0;i<dirty;i++) {
                int index=dirty==count?i:(int)((long)i*count/dirty);
                var pose=state(index,wave);
                resolved[changes.size()]=pose;
                changes.add(new PackageDeltaCodec.Entry(index,PackageDeltaCodec.POSITION,pose));
                if(changes.size()==PackageDeltaCodec.MAX_ENTRIES){feed.acceptedResolved(changes,resolved,tick);changes.clear();}
            }
            if(!changes.isEmpty())feed.acceptedResolved(changes,resolved,tick);
            return System.nanoTime()-started;
        }
        long drain() {
            long started=System.nanoTime();lastWire=lastBatches=0;lastBaselines=lastChanges=0;
            for(;;) {
                var batch=feed.poll(cursor,ClientboundPackageObserverPacket.MAX_RECORDS);if(batch==null)break;
                var packet=new ClientboundPackageObserverPacket(DIM,REGION,1,1,batch.stream(),batch.sequence(),
                        (batch.reset()?ClientboundPackageObserverPacket.RESET:0)|(batch.complete()?ClientboundPackageObserverPacket.COMPLETE:0),batch.baselines(),batch.changes(),tick,batch.stateTicks());
                bytes.clear();ClientboundPackageObserverPacket.STREAM_CODEC.encode(bytes,packet);lastWire+=bytes.readableBytes();lastBatches++;
                var decoded=ClientboundPackageObserverPacket.STREAM_CODEC.decode(bytes);
                if(decoded.sequence()!=nextSequence++ || decoded.stream()!=cursor.stream()
                        || decoded.flags()!=packet.flags() || decoded.serverTick()!=tick
                        || decoded.baselines().size()!=batch.baselines().size()
                        || decoded.changes().size()!=batch.changes().size() || bytes.readableBytes()!=0)
                    throw new AssertionError("Observer feed/codec round trip");
                lastBaselines+=decoded.baselines().size();
                lastChanges+=decoded.changes().size();
                if(!decoded.changes().isEmpty() && decoded.changes().getFirst().id()==0)
                    decodedFirstX=decoded.changes().getFirst().value().x();
            }
            sink=nextSequence;return System.nanoTime()-started;
        }
        public void close(){feed.unsubscribe(cursor);bytes.release();}
    }
    private static double percentile(double[] values,double p){var copy=values.clone();Arrays.sort(copy);return copy[(int)Math.ceil(copy.length*p)-1];}
    public static void main(String[] args) throws Exception {
        var summaries=new ArrayList<String>();var samples=new ArrayList<String>();
        summaries.add("packages,changed,repeat,samples,accept_p50_ms,accept_p95_ms,feed_and_codec_p50_ms,feed_and_codec_p95_ms,total_p95_ms,allocated_bytes_per_wave,wire_bytes_per_wave,batches_per_wave,initial_bytes,initial_cpu_ms");
        samples.add("packages,changed,repeat,sample,accept_ms,feed_and_codec_ms,total_ms,allocated_bytes,wire_bytes,batches");
        var bean=ManagementFactory.getThreadMXBean();var allocation=bean instanceof com.sun.management.ThreadMXBean b?b:null;
        if(allocation!=null && allocation.isThreadAllocatedMemorySupported() && !allocation.isThreadAllocatedMemoryEnabled())allocation.setThreadAllocatedMemoryEnabled(true);
        long thread=Thread.currentThread().threadId();
        for(int count:new int[]{10000,65536,131072})for(int dirty:new int[]{0,count/100,count})for(int repeat=1;repeat<=3;repeat++)try(var scenario=new Scenario(count,dirty)) {
            long until=System.nanoTime()+500_000_000L;int wave=1;
            while(System.nanoTime()<until || wave<8){scenario.accept(wave++);scenario.drain();}
            // Wall-clock warmup performs different iteration counts on different implementations.
            // Reset the pose sequence before measurement so encoded values/byte widths are fixed.
            scenario.accept(1000);scenario.drain();wave=1001;
            int n=dirty==count?32:256;double[] accept=new double[n],downstream=new double[n],total=new double[n];long allocated=0,wire=0,batches=0;
            for(int sample=0;sample<n;sample++) {
                long before=allocation==null?0:allocation.getThreadAllocatedBytes(thread);
                accept[sample]=scenario.accept(wave++)/1e6;downstream[sample]=scenario.drain()/1e6;total[sample]=accept[sample]+downstream[sample];
                long bytes=allocation==null?-1:allocation.getThreadAllocatedBytes(thread)-before;
                allocated+=bytes;wire+=scenario.lastWire;batches+=scenario.lastBatches;
                samples.add(count+","+dirty+","+repeat+","+sample+","+accept[sample]+","+downstream[sample]+","+total[sample]+","+bytes+","+scenario.lastWire+","+scenario.lastBatches);
            }
            if(scenario.feed.size()!=count || scenario.lastChanges!=dirty
                    || (dirty>0 && scenario.decodedFirstX!=state(0,wave-1).x()))
                throw new AssertionError("Final observer feed/codec pose");
            String row=count+","+dirty+","+repeat+","+n+","+percentile(accept,.5)+","+percentile(accept,.95)+","+percentile(downstream,.5)+","+percentile(downstream,.95)
                    +","+percentile(total,.95)+","+(allocated/(double)n)+","+(wire/(double)n)+","+(batches/(double)n)+","+scenario.baselineWire+","+(scenario.baselineCpu/1e6);
            summaries.add(row);System.out.println(row);
        }
        Path output=Path.of(System.getProperty("cmi.benchmark.output", "build/benchmarks/current"));
        Files.createDirectories(output);
        Files.write(output.resolve("package-observers.csv"),summaries);
        Files.write(output.resolve("package-observers-samples.csv"),samples);
    }
}
