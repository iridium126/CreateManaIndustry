package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket.Frame;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket.Shot;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormRingReadyPacket;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

import static com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry.*;
import static org.junit.jupiter.api.Assertions.*;

class StormRingPacketTest {
    private static final StormIdentity IDENTITY = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 1);

    @Test void ringKindSurvivesFiringAndEndFramesInTheHighestSlot() {
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        var axis = new Vec3(0, -1, 0);
        var shot = new Shot(45, 43.5f, Direction.UP);
        var packet = new ClientboundStormRingPacket(IDENTITY, 45, List.of(
                new Frame(CAPACITY - 1, 6, FIRING, true, 40, new Vec3(0, 255, 0), axis,
                        new Vec3(1, 0, 0), Vec3.ZERO, new int[0], shot),
                new Frame(CAPACITY - 2, 5, END, true, 0, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, new int[0], null),
                new Frame(CAPACITY - 3, 4, END, false, 0, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, new int[0], null)));
        try {
            ClientboundStormRingPacket.STREAM_CODEC.encode(bytes, packet);
            var decoded = ClientboundStormRingPacket.STREAM_CODEC.decode(bytes);
            assertEquals(CAPACITY - 1, decoded.frames().getFirst().slot());
            assertEquals(FIRING, decoded.frames().getFirst().phase());
            assertEquals(shot, decoded.frames().getFirst().shot());
            assertTrue(decoded.frames().get(0).excavation());
            assertTrue(decoded.frames().get(1).excavation());
            assertFalse(decoded.frames().get(2).excavation());
            assertEquals(0, bytes.readableBytes());
        } finally {
            bytes.release();
        }
    }

    @Test void referenceAgeIsBoundedByTheServerLifetime() {
        var frame = new Frame(0, 1, GATHER, false, 100, new Vec3(0, 255, 0), new Vec3(0, -1, 0),
                new Vec3(1, 0, 0), Vec3.ZERO, new int[0], null);
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            ClientboundStormRingPacket.STREAM_CODEC.encode(bytes,
                    new ClientboundStormRingPacket(IDENTITY, 100 + MAX_AGE, List.of(frame)));
            assertEquals(1, ClientboundStormRingPacket.STREAM_CODEC.decode(bytes).frames().size());
            bytes.clear();
            ClientboundStormRingPacket.STREAM_CODEC.encode(bytes,
                    new ClientboundStormRingPacket(IDENTITY, 100 + MAX_AGE + 1, List.of(frame)));
            assertThrows(DecoderException.class, () -> ClientboundStormRingPacket.STREAM_CODEC.decode(bytes));
        } finally {
            bytes.release();
        }
    }

    @Test void readinessAcceptsOnlyHolding() {
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            var ids = new int[]{6};
            ServerboundStormRingReadyPacket.STREAM_CODEC.encode(bytes, new ServerboundStormRingReadyPacket(IDENTITY, 9, HOLDING, ids));
            var decoded = ServerboundStormRingReadyPacket.STREAM_CODEC.decode(bytes);
            assertEquals(HOLDING, decoded.phase());
            assertArrayEquals(ids, decoded.ids());
            assertEquals(0, bytes.readableBytes());
            bytes.clear();
            ServerboundStormRingReadyPacket.STREAM_CODEC.encode(bytes, new ServerboundStormRingReadyPacket(IDENTITY, 9, APPROACH, ids));
            assertThrows(DecoderException.class, () -> ServerboundStormRingReadyPacket.STREAM_CODEC.decode(bytes));
        } finally {
            bytes.release();
        }
    }
}
