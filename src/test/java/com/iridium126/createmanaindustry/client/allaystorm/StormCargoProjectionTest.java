package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormCargo;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import static com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.*;
import static org.junit.jupiter.api.Assertions.*;

class StormCargoProjectionTest {
    @Test void appearancesShareWordsAndResetBothBanks() {
        var id = new StormIdentity(ResourceLocation.parse("minecraft:overworld"), 1);
        var cargo = new StormCargoProjection();
        var words = new int[DATA_WORDS];
        cargo.apply(words, new StormCargo(id, true, new int[]{1, 7 << 4 | 2, 8 << 4 | 5}));
        assertEquals(3, cargo.count());
        assertEquals(0x20000001, words[CARGO]);
        assertEquals(5, words[CARGO + 1]);
        cargo.updates.uploaded(0);
        cargo.updates.uploaded(1);
        cargo.apply(words, new StormCargo(id, false, new int[]{3, 7 << 4}));
        assertEquals(2, cargo.count());
        assertEquals(3, words[CARGO]);
        cargo.updates.flush(0, (first, end) -> {
            assertEquals(CARGO, first);
            assertEquals(CARGO + 1, end);
        });
        assertFalse(cargo.updates.pending(0));
        assertTrue(cargo.updates.pending(1));
        cargo.clear(words);
        assertTrue(cargo.updates.pending(0));
        assertEquals(0, cargo.count());
        assertEquals(0, words[CARGO + 1]);
    }
}
