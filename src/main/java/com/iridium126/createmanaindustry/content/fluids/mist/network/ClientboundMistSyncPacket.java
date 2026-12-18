package com.iridium126.createmanaindustry.content.fluids.mist.network;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.function.Consumer;

/**
 * Syncs mist state to tracking clients. Sent when a recipe-based mist
 * activates or deactivates (basin recipes don't have the atomizer's
 * built-in BE sync).
 */
public record ClientboundMistSyncPacket(BlockPos pos, FluidStack fluid, int radius, java.util.UUID owner, net.minecraft.resources.ResourceLocation dimension)
        implements CustomPacketPayload {

    private static final ClientPayloadHandler<ClientboundMistSyncPacket> CLIENT_HANDLER =
            new ClientPayloadHandler<>();

    public static final CustomPacketPayload.Type<ClientboundMistSyncPacket> TYPE =
            new CustomPacketPayload.Type<>(CreateManaIndustry.modLoc("mist_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ClientboundMistSyncPacket> STREAM_CODEC =
            StreamCodec.of(
                    (buffer, packet) -> {
                        buffer.writeResourceLocation(packet.dimension);
                        buffer.writeBoolean(packet.owner != null);
                        if (packet.owner != null) buffer.writeUUID(packet.owner);
                        BlockPos.STREAM_CODEC.encode(buffer, packet.pos);
                        ByteBufCodecs.VAR_INT.encode(buffer, packet.radius);
                        boolean hasFluid = !packet.fluid.isEmpty();
                        buffer.writeBoolean(hasFluid);
                        if (hasFluid) {
                            FluidStack.STREAM_CODEC.encode(buffer, packet.fluid);
                        }
                    },
                    buffer -> {
                        var dimension = buffer.readResourceLocation();
                        var owner = buffer.readBoolean() ? buffer.readUUID() : null;
                        BlockPos pos = BlockPos.STREAM_CODEC.decode(buffer);
                        int radius = ByteBufCodecs.VAR_INT.decode(buffer);
                        boolean hasFluid = buffer.readBoolean();
                        FluidStack fluid = hasFluid ? FluidStack.STREAM_CODEC.decode(buffer) : FluidStack.EMPTY;
                        return new ClientboundMistSyncPacket(pos, fluid, radius, owner, dimension);
                    });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Installs the client receiver during client startup. */
    public static void installClientHandler(Consumer<? super ClientboundMistSyncPacket> handler) {
        CLIENT_HANDLER.install(handler);
    }

    /** Called on the client. */
    public static void handle(ClientboundMistSyncPacket packet, IPayloadContext ctx) {
        ctx.enqueueWork(() -> CLIENT_HANDLER.dispatch(packet));
    }

    /** Send to all players tracking the chunk containing {@code pos}. */
    public static void sendToTracking(Level level, BlockPos pos, FluidStack fluid, int radius) {
        if (level.isClientSide)
            return;
        PacketDistributor.sendToPlayersTrackingChunk(
                (net.minecraft.server.level.ServerLevel) level,
                new net.minecraft.world.level.ChunkPos(pos),
                new ClientboundMistSyncPacket(pos.immutable(), fluid, radius, com.iridium126.createmanaindustry.content.fluids.mist.MistSpace.owner(level, pos), level.dimension().location()));
    }
}
