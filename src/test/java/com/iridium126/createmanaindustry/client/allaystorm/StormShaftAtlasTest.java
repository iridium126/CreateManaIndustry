package com.iridium126.createmanaindustry.client.allaystorm;

import static org.junit.jupiter.api.Assertions.*;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_MOVING_WORDS;
import com.iridium126.createmanaindustry.content.allaystorm.StormShaftPackets.Grid;
import org.junit.jupiter.api.Test;

class StormShaftAtlasTest {
    @Test void immutableReplayDeltaAndRelocation() {
        var atlas = new StormShaftAtlas();
        var none = StormMovingTerrain.Upload.EMPTY;
        var snapshot = new Grid(-9,5,3,2,true,new int[]{0,6},new int[]{0,8200,0,8201,8202,8203});
        assertTrue(atlas.accept(3,snapshot));
        var first = atlas.append(none).patches().getFirst();
        assertEquals(STORM_MOVING_WORDS,first.offset());
        assertEquals(0,atlas.append(none).bytes());
        var edit = new Grid(-9,5,3,2,false,new int[]{1,1},new int[]{8199});
        assertFalse(atlas.accept(2,edit));
        assertTrue(atlas.accept(3,edit));
        var delta = atlas.append(none).patches().getFirst();
        assertEquals(STORM_MOVING_WORDS+1,delta.offset());
        assertArrayEquals(new int[]{8199},delta.words());
        assertEquals(8200,first.words()[1]);
        assertTrue(atlas.accept(2,snapshot));
        assertEquals(12,atlas.words());
        var patches = atlas.append(none).patches();
        assertEquals(STORM_MOVING_WORDS+6,patches.getLast().offset());
        assertEquals(8199,patches.getLast().words()[1]);
        atlas.accept(2,null);
        assertEquals(STORM_MOVING_WORDS,atlas.append(none).patches().getFirst().offset());
        atlas.invalidateNative();
        assertEquals(6,atlas.append(none).patches().getFirst().length());
        atlas.clear();
        assertEquals(0,atlas.words());
        assertEquals(0,atlas.append(none).bytes());
    }
}
