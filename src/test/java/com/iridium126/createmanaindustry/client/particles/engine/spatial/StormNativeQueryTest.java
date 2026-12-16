package com.iridium126.createmanaindustry.client.particles.engine.spatial;

import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages;
import net.minecraft.world.phys.Vec3;

import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;
import static org.junit.jupiter.api.Assertions.*;

class StormNativeQueryTest {
    private final StormIdentity id = new StormIdentity(ResourceLocation.parse("minecraft:overworld"), 42);
    private final AABB box = new AABB(-2, 64, 5, 8, 80, 6);

    @Test void deferredTerrainUploadKeepsTheCaptureOrigin() {
        ParticleSpace.beginStorm(new Vec3(29_999_984.125, 256, -29_999_984.375));
        StormControlTerrain batch;
        try {
            var origin = ParticleSpace.storm();
            var section = new StormCollisionPages.Section((origin.x() >> 4) - 1, 19, (origin.z() >> 4) + 2);
            batch = StormControlTerrain.capture(java.util.Map.of(section, StormCollisionPages.page(1, new int[128])));
        } finally {
            ParticleSpace.beginStorm(Vec3.ZERO);
        }
        var input = ByteBuffer.allocate(batch.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        batch.write(input);
        assertEquals(-1, input.getInt(0));
        assertEquals(3, input.getInt(4));
        assertEquals(2, input.getInt(8));
    }

    @Test void frozenQueryReconstructsLargePositionsWithoutTranslatingVelocity() {
        var origin = new ParticleSpace(29999872,256,-29999872);
        var bounds = box.move(origin.x()+.125,origin.y(),origin.z()-.375);
        var query = new StormNativeQuery(new Request(id,17,2,List.of(bounds),List.of()),9,origin);
        var input = ByteBuffer.allocate(query.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        query.write(input);
        assertEquals(-1.875f,input.getFloat(0));
        assertEquals(4.625f,input.getFloat(8));
        var output = ByteBuffer.allocate(STORM_DOME_BATCH_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        output.putInt(STORM_INTERACTION_OFFSET,1);
        int row = STORM_INTERACTION_OFFSET + 4 * STORM_INTERACTION_SLOTS;
        output.putFloat(row+4,.125f).putFloat(row+8,64.5f).putFloat(row+12,-.375f).putFloat(row+16,.25f);
        var sample = query.decode(output,101).records().getFirst();
        assertEquals(29999872.125,sample.position().x);
        assertEquals(-29999872.375,sample.position().z);
        assertEquals(320.5,sample.position().y);
        assertEquals(.25,sample.velocity().x);
    }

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
