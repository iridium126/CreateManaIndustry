package com.iridium126.createmanaindustry.compat.trickster.net;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record ClientboundPartitionImpactPacket(ResourceLocation dimension, long tick, List<Impact> impacts)
        implements CustomPacketPayload {
    public enum Kind {
        MELEE(1.4f, .4f, .80f), BEAM(2.8f, .7f, 1.25f), BLAST(3.6f, .7f, 1.4f), PROJECTILE(1, .3f, .65f);

        public final float radius, duration, intensity;

        Kind(float radius, float duration, float intensity) {
            this.radius = radius;
            this.duration = duration;
            this.intensity = intensity;
        }
    }

    public record Impact(UUID field, int face, Vec3 point, Kind kind) {}

    public static final int LIMIT = 64;
    private static final Kind[] KINDS = Kind.values();
    public static final Type<ClientboundPartitionImpactPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CreateManaIndustry.MODID, "partition_impact"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ClientboundPartitionImpactPacket> STREAM_CODEC =
            StreamCodec.of(ClientboundPartitionImpactPacket::encode, ClientboundPartitionImpactPacket::decode);
    private static final ClientPayloadHandler<ClientboundPartitionImpactPacket> CLIENT = new ClientPayloadHandler<>();

    private static void encode(RegistryFriendlyByteBuf buf, ClientboundPartitionImpactPacket packet) {
        if (packet.impacts.isEmpty() || packet.impacts.size() > LIMIT)
            throw new IllegalArgumentException("Invalid Partition impact batch");
        buf.writeResourceLocation(packet.dimension);
        buf.writeVarLong(packet.tick);
        buf.writeVarInt(packet.impacts.size());
        for (var impact : packet.impacts) {
            buf.writeUUID(impact.field);
            buf.writeByte(impact.face | impact.kind.ordinal() << 3);
            // Fixed point preserves sub-block detail at the world border.
            writeComponent(buf, impact.point.x);
            writeComponent(buf, impact.point.y);
            writeComponent(buf, impact.point.z);
        }
    }

    private static ClientboundPartitionImpactPacket decode(RegistryFriendlyByteBuf buf) {
        var dimension = buf.readResourceLocation();
        long tick = buf.readVarLong();
        int count = buf.readVarInt();
        if (tick < 0 || count < 1 || count > LIMIT) throw new DecoderException("Invalid Partition impact batch");
        var impacts = new ArrayList<Impact>(count);
        for (int i = 0; i < count; i++) {
            var field = buf.readUUID();
            int packed = buf.readUnsignedByte();
            int face = packed & 7, kind = packed >>> 3;
            var point = new Vec3(readComponent(buf), readComponent(buf), readComponent(buf));
            if (face >= 6 || kind >= KINDS.length || Math.abs(point.x) > 30_000_000 || Math.abs(point.z) > 30_000_000
                    || Math.abs(point.y) > Integer.MAX_VALUE)
                throw new DecoderException("Invalid Partition impact");
            impacts.add(new Impact(field, face, point, KINDS[kind]));
        }
        return new ClientboundPartitionImpactPacket(dimension, tick, List.copyOf(impacts));
    }

    private static void writeComponent(RegistryFriendlyByteBuf buf, double component) {
        long fixed = Math.round(component * 256);
        buf.writeVarLong((fixed << 1) ^ (fixed >> 63));
    }

    private static double readComponent(RegistryFriendlyByteBuf buf) {
        long encoded = buf.readVarLong();
        return ((encoded >>> 1) ^ -(encoded & 1)) / 256.0;
    }

    public static void installClientHandler(Consumer<ClientboundPartitionImpactPacket> handler) { CLIENT.install(handler); }

    public static void handle(ClientboundPartitionImpactPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> CLIENT.dispatch(packet));
    }

    @Override public Type<ClientboundPartitionImpactPacket> type() { return TYPE; }
}
