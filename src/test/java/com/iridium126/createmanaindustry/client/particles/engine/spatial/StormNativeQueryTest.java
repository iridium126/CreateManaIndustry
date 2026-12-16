package com.iridium126.createmanaindustry.client.particles.engine.spatial;

import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;
import static org.junit.jupiter.api.Assertions.*;

class StormNativeQueryTest {
    private final StormIdentity id = new StormIdentity(ResourceLocation.parse("minecraft:overworld"), 42);
    private final AABB box = new AABB(-2, 64, 5, 8, 80, 6);

    @Test void mixedRequestPreservesOrderAndIgnoresStaleRows() {
        var query = new StormNativeQuery(new Request(id, 17, 2, List.of(box), List.of(131071)), 9);
        var input = ByteBuffer.allocate(query.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        query.write(input);
        assertEquals(3 * STORM_PLAYER_BYTES, input.position());
        assertEquals(-2f, input.getFloat(0));
        assertEquals(80f, input.getFloat(20));
        assertEquals(131071f, input.getFloat(32));

        var output = ByteBuffer.allocate(STORM_DOME_BATCH_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        output.putInt(STORM_INTERACTION_OFFSET, 3);
        output.putInt(STORM_INTERACTION_OFFSET + 4, 1);
        int rows = STORM_INTERACTION_OFFSET + 4 * STORM_INTERACTION_SLOTS;
        output.putInt(rows, 1);
        output.putInt(rows + STORM_INTERACTION_STRIDE, 2);
        output.putInt(rows + 2 * STORM_INTERACTION_STRIDE, 131071);
        output.putFloat(rows + 2 * STORM_INTERACTION_STRIDE + 16, 1.25f);
        var samples = query.decode(output, 101);
        assertEquals(0, samples.completeRegions());
        assertEquals(3, samples.records().size());
        assertEquals(131071, samples.records().getLast().member());
        assertEquals(1.25, samples.records().getLast().velocity().x);
        output.putInt(STORM_INTERACTION_OFFSET, 0);
        output.putInt(STORM_INTERACTION_OFFSET + 4, 0);
        assertTrue(query.decode(output, 102).records().isEmpty());
        assertEquals(1, query.decode(output, 102).completeRegions());
    }

    @Test void rejectsBudgetOverflowBeforeWritingNativeBuffers() {
        assertThrows(IllegalArgumentException.class, () ->
                new StormNativeQuery(new Request(id, 1, 257, List.of(box), List.of(0)), 0));
        assertThrows(IllegalArgumentException.class, () ->
                new StormNativeQuery(new Request(id, 1, 1, List.of()), 0));
    }
}
