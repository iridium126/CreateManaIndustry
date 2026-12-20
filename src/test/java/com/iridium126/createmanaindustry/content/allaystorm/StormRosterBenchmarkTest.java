package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.Arrays;
import java.util.BitSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;


@EnabledIfEnvironmentVariable(named = "CMI_ROSTER_BENCH", matches = "1")
class StormRosterBenchmarkTest {
    @Test void repeatedDraws() {
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        var center = new Vec3(12, 128, -5);
        var slots = new Vec3[64];
        for (int i = 0; i < slots.length; i++) slots[i] = StarfallColumnRules.gather(center.add(8,-8,0), i, 17);
        for (int count : new int[]{4096, 65536, 131072}) {
            var data = AllayStormData.create(BlockPos.containing(center), count, 0, 1234);
            data.count = count;
            var reserved = new BitSet();
            var index = new StormNearbyRoster();
            long[] nanos = new long[40];
            long bytes = 0;
            int hash = 0;
            for (int i = -20; i < nanos.length; i++) {
                long before = bean.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                var roster = index.refresh(data, center, 1000 + i, reserved, null, 0);
                var match = roster.match(slots, 17);
                long elapsed = System.nanoTime() - start;
                if (i >= 0) {
                    nanos[i] = elapsed;
                    bytes += bean.getCurrentThreadAllocatedBytes() - before;
                }
                hash = 31 * hash + Arrays.hashCode(match.members());
                hash = 31 * hash + Double.hashCode(match.farthest());
            }
            Arrays.sort(nanos);
            System.out.printf("members=%d median_us=%d p95_us=%d bytes=%d hash=%d%n",
                    count, nanos[20]/1000, nanos[37]/1000, bytes/nanos.length, hash);
        }
    }
}
