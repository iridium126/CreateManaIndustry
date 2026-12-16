package com.iridium126.createmanaindustry.content.allaystorm.network;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** GPU hit candidate only. Combat values are exclusively calculated by the server. */
public record ServerboundStormHitPacket(ResourceLocation dimension, long epoch, int memberIdx,
        long attackSeq, double x, double y, double z,
        double memberX, double memberY, double memberZ) implements CustomPacketPayload {
    public StormIdentity identity() { return new StormIdentity(dimension, epoch); }
    public Vec3 contact() { return new Vec3(x, y, z); }
    public Vec3 memberCenter() { return new Vec3(memberX, memberY, memberZ); }
    public boolean finite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Double.isFinite(memberX) && Double.isFinite(memberY) && Double.isFinite(memberZ);
    }
    public static final Type<ServerboundStormHitPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(CreateManaIndustry.MODID, "storm_hit"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ServerboundStormHitPacket> STREAM_CODEC =
            StreamCodec.of(ServerboundStormHitPacket::encode, ServerboundStormHitPacket::decode);

    private static void encode(RegistryFriendlyByteBuf b, ServerboundStormHitPacket p) {
        ResourceLocation.STREAM_CODEC.encode(b, p.dimension);
        b.writeLong(p.epoch); b.writeVarInt(p.memberIdx); b.writeVarLong(p.attackSeq);
        b.writeDouble(p.x); b.writeDouble(p.y); b.writeDouble(p.z);
        b.writeDouble(p.memberX); b.writeDouble(p.memberY); b.writeDouble(p.memberZ);
    }
    private static ServerboundStormHitPacket decode(RegistryFriendlyByteBuf b) {
        var p = new ServerboundStormHitPacket(ResourceLocation.STREAM_CODEC.decode(b), b.readLong(),
                b.readVarInt(), b.readVarLong(), b.readDouble(), b.readDouble(), b.readDouble(),
                b.readDouble(), b.readDouble(), b.readDouble());
        if (p.attackSeq < 1 || p.memberIdx < 0 || p.memberIdx >= 131072 || !p.finite())
            throw new DecoderException("Invalid storm hit candidate");
        return p;
    }
    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    public static void handle(ServerboundStormHitPacket packet, IPayloadContext ctx) {
        ctx.enqueueWork(() -> com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager.handleHit(packet, ctx));
    }
}
