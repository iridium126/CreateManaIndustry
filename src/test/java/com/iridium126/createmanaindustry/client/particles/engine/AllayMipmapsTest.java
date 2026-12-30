package com.iridium126.createmanaindustry.client.particles.engine;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AllayMipmapsTest {
    @Test void transparentBlackDoesNotDimPartialCoverage() {
        var base = ByteBuffer.allocate(ParticleAtlasLayout.ALLAY_WIDTH * ParticleAtlasLayout.ALLAY_HEIGHT * 4);
        base.putInt(0, 0x28B3E8A0);
        for (int level = 1; level <= ParticleAtlasLayout.ALLAY_MAX_MIP; level++) {
            var mip = ByteBuffer.allocate(32 * 32 * 4);
            mip.putInt(0, 0x00000027);
            mip.putInt(4, 0x08091000);
            AllayMipmaps.weightRgb(base, mip, level);
            assertEquals(0x28B3E827, mip.getInt(0));
            assertEquals(0x08091000, mip.getInt(4));
        }
    }

    @Test void usesAlphaWeightsAcrossRowsAndRetainsDriverAlpha() {
        var base = ByteBuffer.allocate(ParticleAtlasLayout.ALLAY_WIDTH * ParticleAtlasLayout.ALLAY_HEIGHT * 4);
        base.putInt(0, 0xFF0000C0);
        base.putInt(ParticleAtlasLayout.ALLAY_WIDTH * 4, 0x0000FF40);
        var mip = ByteBuffer.allocate(16 * 16 * 4);
        mip.putInt(0, 0x00000041);
        AllayMipmaps.weightRgb(base, mip, 1);
        assertEquals(0xBF004041, mip.getInt(0));
    }
}
