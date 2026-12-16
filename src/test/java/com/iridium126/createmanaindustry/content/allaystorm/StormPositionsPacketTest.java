package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.*;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormPositionsPacketTest {
    private final StormPositionFrame frame = new StormPositionFrame(3, 35.25f, 65, -19);
    private final ResourceLocation dimension = ResourceLocation.parse("minecraft:overworld");
    private RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
    }

    @Test void bothDirectionsPreserveFastVelocitiesAndIdentity() {
        for (float velocity : new float[]{-32, -18, -12, -8, -6, 6, 8, 12, 18, 32}) {
            var entries = new float[]{131071, 0, 123.0625f, -20, 45, velocity, -velocity, velocity};
            var buffer = buffer();
            try {
                var packet = new ServerboundStormPositionsPacket(dimension, 42, 100, frame, entries);
                ServerboundStormPositionsPacket.STREAM_CODEC.encode(buffer, packet);
                var decoded = ServerboundStormPositionsPacket.STREAM_CODEC.decode(buffer);
                assertEquals(packet.identity(), decoded.identity());
                assertArrayEquals(entries, decoded.entries());
                buffer.clear();
                var relay = new ClientboundStormPositionsPacket(decoded.dimension(), decoded.epoch(), decoded.gameTime(), decoded.frame(), decoded.entries());
                ClientboundStormPositionsPacket.STREAM_CODEC.encode(buffer, relay);
                var received = ClientboundStormPositionsPacket.STREAM_CODEC.decode(buffer);
                assertEquals(packet.identity(), received.identity());
                assertEquals(100, received.gameTime());
                assertEquals(frame, received.frame());
                assertArrayEquals(entries, received.entries());
                assertFalse(buffer.isReadable());
            } finally { buffer.release(); }
        }
    }

    @Test void invalidInputAndOversizedWireAreRejected() {
        for (float value : new float[]{Float.NaN, Float.POSITIVE_INFINITY, 32.0625f}) {
            var buffer = buffer();
            try {
                var packet = new ServerboundStormPositionsPacket(dimension, 42, 100, frame, new float[]{0, 0, 0, 0, 0, value, 0, 0});
                assertThrows(Exception.class, () -> ServerboundStormPositionsPacket.STREAM_CODEC.encode(buffer, packet));
            } finally { buffer.release(); }
        }
        var buffer = buffer();
        try {
            buffer.writeResourceLocation(dimension); buffer.writeLong(42); buffer.writeVarLong(100); buffer.writeVarLong(3); buffer.writeZero(12); buffer.writeVarInt(257);
            assertThrows(Exception.class, () -> ServerboundStormPositionsPacket.STREAM_CODEC.decode(buffer));
        } finally { buffer.release(); }
    }

    @Test void frameRejectsStaleGenerationAndInvalidOriginAndClockRejectsReplays() {
        assertTrue(frame.valid(3, 34, 64, -20));
        assertFalse(frame.valid(4, 34, 64, -20));
        assertFalse(frame.valid(3, 400, 64, -20));
        assertFalse(new StormPositionFrame(3, Float.NaN, 0, 0).valid(3, 0, 0, 0));
        var clock = new StormStreamClock();
        var id = new StormIdentity(dimension, 42);
        assertTrue(clock.acceptSnapshot(id, id, dimension, 100));
        assertFalse(clock.acceptSnapshot(id, id, dimension, 100));
        assertFalse(clock.acceptSnapshot(id, id, dimension, 99));
        clock.reset();
        assertTrue(clock.acceptSnapshot(id, id, dimension, 99));
    }

    @Test void gpuSamplesSaveTwelveBytesEachAndDoubleFallbackIsExact() {
        var b = buffer();
        try {
            var codec = StormTraffic.measure(StormInteractionPackets.Samples.CODEC);
            var id = new StormIdentity(dimension, 42);
            int compactSize = 0;
            for (double x : new double[]{(float) 123.45, 123.45}) {
                var sample = new StormInteractionPackets.Sample(131071, new net.minecraft.world.phys.Vec3(x, 64, -20),
                        new net.minecraft.world.phys.Vec3(-1.25, 2, 3));
                var batch = new StormInteractionPackets.Samples(id, 1, 100, 2, 1,
                        java.util.Collections.nCopies(512, sample));
                codec.encode(b, batch);
                if (compactSize == 0) compactSize = b.readableBytes();
                else assertEquals(512 * 12, b.readableBytes() - compactSize);
                assertEquals(batch, codec.decode(b));
                assertFalse(b.isReadable());
                b.clear();
            }
            assertTrue(StormTraffic.report(false).stream().anyMatch(line -> line.startsWith("out storm_interaction_samples")));
        } finally { b.release(); }
    }

    @Test void centerRoundTripPreservesIdentityAndGrowth() {
        var packet = new ClientboundStormCenterPacket(dimension, 42, 1, 2, 3, 2, 0, 65536, 100);
        var buffer = buffer();
        try {
            ClientboundStormCenterPacket.STREAM_CODEC.encode(buffer, packet);
            assertEquals(packet, ClientboundStormCenterPacket.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally { buffer.release(); }
    }
}
