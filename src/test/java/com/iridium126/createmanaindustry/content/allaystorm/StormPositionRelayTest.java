package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;

class StormPositionRelayTest {
    private final StormIdentity id = new StormIdentity(ResourceLocation.parse("minecraft:overworld"), 8);
    private final StormPositionRelay relay = new StormPositionRelay();
    private final StormPositionRelay.Observer observer = new StormPositionRelay.Observer();
    private final BitSet reserved = new BitSet(), dead = new BitSet();
    private final Vec3 origin = new Vec3(1000, 80, -200);

    private void publish(long tick) {
        var frame = new StormPositionFrame(3, origin);
        float[] rows = new float[32];
        int[] offsets = {32, 200, 96, 100};
        for (int i = 0; i < offsets.length; i++)
            assertTrue(frame.append(rows, i * 8, new StormInteractionPackets.Sample(i,
                    origin.add(offsets[i], 0, 0), Vec3.ZERO)));
        relay.publish(new ServerboundStormPositionsPacket(id.dimension(), id.epoch(), tick, frame, rows));
    }

    @Test void recoveryKeepsSourceTimesAndNeverRevivesInvalidOrOlderMembers() {
        var frame = new StormPositionFrame(3, origin);
        for (int i = 0; i < 6; i++) {
            float[] rows = {i,0,1,0,0,0,0,0, 8,0,i,0,0,0,0,0};
            relay.publish(new ServerboundStormPositionsPacket(id.dimension(), id.epoch(), 10+i, frame, rows));
        }
        relay.invalidate(4);
        reserved.set(3);
        dead.set(2);
        var frames = relay.recover(id, 3, 4, origin, reserved, dead, 16);
        assertEquals(java.util.List.of(10L, 11L, 15L), frames.stream().map(ClientboundStormPositionsPacket::gameTime).toList());
        assertEquals(4, frames.getLast().frame().generation());
        assertEquals(16, frames.getLast().entries().length);
        assertEquals(5, frames.getLast().entries()[10]);
        assertEquals(8, frames.getFirst().entries().length);
        assertTrue(relay.recover(id, 4, 5, origin, reserved, dead, 16).isEmpty());
        assertTrue(relay.recover(id, 3, 4, origin, reserved, dead, 28).isEmpty());
        assertTrue(relay.recover(id, 3, 4, origin.add(80,0,0), reserved, dead, 16).isEmpty());
        relay.clear();
        assertTrue(relay.recover(id, 3, 4, origin, reserved, dead, 16).isEmpty());
    }

    @Test void recoveryCapsAtTwoFullPackets() {
        for (int i = 0; i < 4; i++) {
            float[] rows = new float[256*8];
            for (int j=0;j<256;j++) rows[j*8] = 256*i+j;
            relay.publish(new ServerboundStormPositionsPacket(id.dimension(), id.epoch(), i,
                    new StormPositionFrame(3, origin), rows));
        }
        var frames = relay.recover(id,3,3,origin,reserved,dead,4);
        assertEquals(2,frames.size());
        assertEquals(2,frames.getFirst().gameTime());
    }

    private ClientboundStormPositionsPacket select(long now) {
        return relay.select(observer, origin, reserved, dead, id, 3, now, true);
    }

    @Test void filtersByWorldDistanceAndThrottlesOnlyMidRangePerObserver() {
        publish(10);
        reserved.set(3);
        var first = select(10).entries();
        assertEquals(24, first.length);
        assertEquals(0, first[0]);
        assertEquals(2, first[8]);
        assertEquals(3, first[16]);
        publish(14);
        var second = select(14).entries();
        assertEquals(16, second.length);
        assertEquals(3, second[8]);
        var other = relay.select(new StormPositionRelay.Observer(), origin.add(200, 0, 0), reserved, dead, id, 3, 14, false);
        assertEquals(1, other.entries()[0]);
        publish(20);
        assertEquals(24, select(20).entries().length);
    }

    @Test void staleIdentityHandoffMotionAndDeathPreventReplay() {
        publish(10);
        assertNull(select(17));
        assertNull(relay.select(observer, origin, reserved, dead, id, 4, 11, true));
        assertNull(relay.select(observer, origin, reserved, dead, new StormIdentity(id.dimension(), 9), 3, 11, true));
        dead.set(0);
        relay.invalidate(2);
        assertNull(select(11));
        relay.clear();
        dead.clear();
        assertNull(select(12));
    }

    @Test void rejectsUnrepresentableSamplesWithoutPartiallyWriting() {
        var frame = new StormPositionFrame(1, origin);
        var rows = new float[8];
        for (var sample : new StormInteractionPackets.Sample[]{
                new StormInteractionPackets.Sample(1, origin.add(321, 0, 0), Vec3.ZERO),
                new StormInteractionPackets.Sample(2, origin, new Vec3(0, 33, 0)),
                new StormInteractionPackets.Sample(3, origin, new Vec3(0, 0, Double.NaN))})
            assertFalse(frame.append(rows, 0, sample));
        assertArrayEquals(new float[8], rows);
    }
}
