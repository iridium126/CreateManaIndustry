package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import java.util.BitSet;
import java.util.stream.IntStream;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.*;

class StormRosterUpdatesTest {
    private static ClientboundStormWavePacket column(int id, int start) {
        return new ClientboundStormColumnPacket(Level.OVERWORLD.location(), 87, id, false,
                123, 0, 8, 32, 36.34f, 80, 1500, 64.02f, -2300, 120, 1500, -2300, 32,
                IntStream.range(start, start + 64).toArray()).snapshot();
    }

    private static BitSet flushed(StarfallGpuBuffers gpu, int bank) {
        var bits = new BitSet();
        gpu.flushRoster(bank, bits::set);
        return bits;
    }

    @Test void completionOnlyUpdatesOneAssignmentAndOneCountPerBank() {
        var gpu = new StarfallGpuBuffers();
        var waves = new ClientboundStormWavePacket[68];
        waves[4] = column(12, 0);
        gpu.rebuild(waves);
        for (int bank = 0; bank < 2; bank++) assertTrue(flushed(gpu, bank).get(HEADER));
        gpu.completed(12, BitSet.valueOf(new long[]{1}));
        var expected = new BitSet();
        expected.set(HEADER);
        expected.set(HEADER + ROSTER + 4 * WAVE_WORDS + 19);
        assertEquals(expected, flushed(gpu, 1));
        assertTrue(flushed(gpu, 1).isEmpty());
        assertEquals(expected, flushed(gpu, 0));

        // A late removal of slot 4 must not clear the new owner in slot 5.
        waves[5] = column(13, 0);
        gpu.rebuild(waves);
        flushed(gpu, 0);
        waves[4] = null;
        gpu.rebuild(waves);
        assertFalse(flushed(gpu, 0).get(HEADER));
        gpu.completed(13, BitSet.valueOf(new long[]{1}));
        assertTrue(flushed(gpu, 0).get(HEADER));
    }

    @Test void sparseChangesCoalesceAndStayBounded() {
        var updates = new StormRosterUpdates(100, 131072);
        var words = new int[131172];
        updates.flush(0, (a,b) -> {});
        for (int i = 100; i < words.length; i += 1000) updates.set(words, i, 1);
        var ranges = new BitSet();
        int[] calls = {0};
        updates.flush(0, (a,b) -> { ranges.set(a,b); calls[0]++; });
        assertTrue(calls[0] <= 32);
        for (int i = 100; i < words.length; i += 1000) assertTrue(ranges.get(i));
        assertTrue(updates.pending(1));
        updates.set(words, 100, 1);
        assertFalse(updates.pending(0));
    }
}
