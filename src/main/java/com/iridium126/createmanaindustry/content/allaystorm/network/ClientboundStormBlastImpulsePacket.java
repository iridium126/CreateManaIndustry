package com.iridium126.createmanaindustry.content.allaystorm.network;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import io.netty.handler.codec.DecoderException;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** One visual impulse sent with a StormBlast's explosion effects. */
public record ClientboundStormBlastImpulsePacket(ResourceLocation dimension, Vec3 center, float power)
        implements CustomPacketPayload {
    public static final Type<ClientboundStormBlastImpulsePacket> TYPE =
            new Type<>(CreateManaIndustry.modLoc("storm_blast_impulse"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ClientboundStormBlastImpulsePacket> STREAM_CODEC =
            StreamCodec.of(ClientboundStormBlastImpulsePacket::encode, ClientboundStormBlastImpulsePacket::decode);
    private static final ClientPayloadHandler<ClientboundStormBlastImpulsePacket> CLIENT = new ClientPayloadHandler<>();

    private static void encode(RegistryFriendlyByteBuf out, ClientboundStormBlastImpulsePacket packet) {
        out.writeResourceLocation(packet.dimension);
        out.writeDouble(packet.center.x).writeDouble(packet.center.y).writeDouble(packet.center.z);
        out.writeFloat(packet.power);
    }

    private static ClientboundStormBlastImpulsePacket decode(RegistryFriendlyByteBuf in) {
        ResourceLocation dimension = in.readResourceLocation();
        Vec3 center = new Vec3(in.readDouble(), in.readDouble(), in.readDouble());
        float power = in.readFloat();
        if (!Float.isFinite((float) center.x) || !Float.isFinite((float) center.y)
                || !Float.isFinite((float) center.z) || !Float.isFinite(2 * power) || power <= 0)
            throw new DecoderException("Invalid StormBlast impulse");
        return new ClientboundStormBlastImpulsePacket(dimension, center, power);
    }

    public static void installClientHandler(Consumer<? super ClientboundStormBlastImpulsePacket> handler) {
        CLIENT.install(handler);
    }

    public static void handle(ClientboundStormBlastImpulsePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> CLIENT.dispatch(packet));
    }

    @Override public Type<ClientboundStormBlastImpulsePacket> type() { return TYPE; }
}
