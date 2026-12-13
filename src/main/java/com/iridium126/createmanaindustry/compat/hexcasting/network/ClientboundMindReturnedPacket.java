package com.iridium126.createmanaindustry.compat.hexcasting.network;

import java.util.function.Consumer;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Tells clients that an allay's mind came back, so the {@code hexcasting:brainswept}
 * persistent flag Hexcasting's {@code MsgBrainsweepAck} planted on their copy of
 * the entity is cleared again.
 * <p>
 * Hexcasting only ships a setter: {@code BrainsweepingEvents} blocks entity
 * interactions on the client while that flag is set, and a cleared server tag
 * alone would leave players unable to hand the restored allay anything until the
 * entity is re-tracked. The tag name is duplicated as a constant here so this
 * packet never links against Hexcasting classes -- it must stay loadable when
 * Hexcasting is absent.
 */
public record ClientboundMindReturnedPacket(int entityId) implements CustomPacketPayload {

    /** Hexcasting's persistent-data key; mirrors {@code ForgeXplatImpl.TAG_BRAINSWEPT}. */
    public static final String BRAINSWEPT_TAG = "hexcasting:brainswept";

    public static final Type<ClientboundMindReturnedPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CreateManaIndustry.MODID, "mind_returned"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ClientboundMindReturnedPacket> STREAM_CODEC =
            StreamCodec.of(ClientboundMindReturnedPacket::encode, ClientboundMindReturnedPacket::decode);
    private static final ClientPayloadHandler<ClientboundMindReturnedPacket> CLIENT = new ClientPayloadHandler<>();

    private static void encode(RegistryFriendlyByteBuf out, ClientboundMindReturnedPacket packet) {
        out.writeVarInt(packet.entityId);
    }

    private static ClientboundMindReturnedPacket decode(RegistryFriendlyByteBuf in) {
        int entityId = in.readVarInt();
        if (entityId < 0) {
            throw new DecoderException("Invalid mind-returned entity id");
        }
        return new ClientboundMindReturnedPacket(entityId);
    }

    public static void install(PayloadRegistrar registrar) {
        registrar.playToClient(TYPE, STREAM_CODEC, ClientboundMindReturnedPacket::handle);
    }

    public static void installClientHandler(Consumer<? super ClientboundMindReturnedPacket> handler) {
        CLIENT.install(handler);
    }

    public static void handle(ClientboundMindReturnedPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> CLIENT.dispatch(packet));
    }

    @Override
    public Type<ClientboundMindReturnedPacket> type() {
        return TYPE;
    }
}
