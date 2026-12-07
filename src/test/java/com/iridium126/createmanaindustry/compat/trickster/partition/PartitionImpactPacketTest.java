package com.iridium126.createmanaindustry.compat.trickster.partition;

import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Impact;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Kind;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.Collections;
import java.util.UUID;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PartitionImpactPacketTest {
    @Test void preservesFacesAndFractionalCoordinatesAtLargeOffsets() {
        var impact = new Impact(UUID.randomUUID(), 5, new Vec3(-29_999_980.125, 20_000_000.75, 29_999_980.25), Kind.BLAST);
        var packet = new ClientboundPartitionImpactPacket(Level.OVERWORLD.location(), 20,
                Collections.nCopies(ClientboundPartitionImpactPacket.LIMIT, impact));
        var encoded = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            ClientboundPartitionImpactPacket.STREAM_CODEC.encode(encoded, packet);
            assertEquals(packet, ClientboundPartitionImpactPacket.STREAM_CODEC.decode(encoded));
            assertFalse(encoded.isReadable());
        } finally {
            encoded.release();
        }
    }

    @Test void rejectsOversizedBatchesBeforeReadingEntries() {
        var encoded = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try {
            encoded.writeResourceLocation(Level.OVERWORLD.location());
            encoded.writeVarLong(20);
            encoded.writeVarInt(ClientboundPartitionImpactPacket.LIMIT + 1);
            assertThrows(DecoderException.class, () -> ClientboundPartitionImpactPacket.STREAM_CODEC.decode(encoded));
        } finally {
            encoded.release();
        }
    }
}
