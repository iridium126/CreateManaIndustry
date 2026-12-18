package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** One event per committed module. No plot coordinates or per-particle traffic. */
public record StormConstruction(UUID body, BlockPos[] cells) implements CustomPacketPayload {
    public static final Type<StormConstruction> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("createmanaindustry","storm_build"));
    private static final ClientPayloadHandler<StormConstruction> CLIENT = new ClientPayloadHandler<>();
    public static final StreamCodec<RegistryFriendlyByteBuf,StormConstruction> CODEC = StreamCodec.of((out,p) -> {
        out.writeUUID(p.body);
        out.writeByte(p.cells.length);
        for (var cell : p.cells) out.writeBlockPos(cell);
    }, in -> {
        var id = in.readUUID();
        int count = in.readUnsignedByte();
        if (count > 9 || count == 0) throw new io.netty.handler.codec.DecoderException("Invalid factory size");
        var cells = new BlockPos[count];
        for (int i = 0; i < count; i++) cells[i] = in.readBlockPos();
        return new StormConstruction(id,cells);
    });
    @Override public Type<StormConstruction> type() { return TYPE; }
    public static void install(Consumer<StormConstruction> handler) { CLIENT.install(handler); }
    public static void handle(StormConstruction p, IPayloadContext ctx) { ctx.enqueueWork(() -> CLIENT.dispatch(p)); }

    static void send(ServerLevel level, Set<UUID> viewers, StormGeodeSable.Body body, StormMachine machine) {
        var cells = machine.targets.keySet().stream().map(p -> p.subtract(body.plotAnchor())).toArray(BlockPos[]::new);
        var packet = new StormConstruction(body.id(),cells);
        for (var id : viewers) if (level.getPlayerByUUID(id) instanceof ServerPlayer player)
            PacketDistributor.sendToPlayer(player,packet);
    }
}
