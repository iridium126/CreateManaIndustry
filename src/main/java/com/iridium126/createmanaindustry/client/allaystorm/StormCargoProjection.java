package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormCargo;
import java.util.Arrays;
import static com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.*;

/** Eight four-bit appearances per word, independent of combat assignments. */
final class StormCargoProjection {
    final StormRosterUpdates updates = new StormRosterUpdates(CARGO, ROSTER / 8);
    private int count;

    int count() { return count; }

    void apply(int[] words, StormCargo packet) {
        if (packet.reset()) clear(words);
        for (int entry : packet.entries()) {
            int offset = CARGO + (entry >>> 7);
            int shift = (entry >>> 4 & 7) * 4;
            int previous = words[offset] >>> shift & 15;
            int next = entry & 15;
            if (previous == next) continue;
            if (previous == 0) count++;
            if (next == 0) count--;
            updates.set(words, offset, (words[offset] & ~(15 << shift)) | next << shift);
        }
    }

    void clear(int[] words) {
        if (count == 0) return;
        count = 0;
        Arrays.fill(words, CARGO, DATA_WORDS, 0);
        updates.reset();
    }
}
