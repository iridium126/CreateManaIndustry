package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import io.netty.handler.codec.DecoderException;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Appearance only. Empty is zero. A snapshot starts with exactly one reset, even if empty. */
public record StormCargo(StormIdentity identity, boolean reset, int[] entries) implements CustomPacketPayload {
    public static final Type<StormCargo> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("createmanaindustry", "storm_cargo"));
    private static final ClientPayloadHandler<StormCargo> CLIENT = new ClientPayloadHandler<>();
    static final int PAGE = 1024;
    public static final StreamCodec<RegistryFriendlyByteBuf, StormCargo> CODEC = StreamCodec.of((out, p) -> {
        out.writeResourceLocation(p.identity.dimension());
        out.writeLong(p.identity.epoch());
        out.writeBoolean(p.reset);
        out.writeVarInt(p.entries.length);
        for (int entry : p.entries) out.writeVarInt(entry);
    }, in -> {
        var id = new StormIdentity(in.readResourceLocation(), in.readLong());
        boolean reset = in.readBoolean();
        int size = in.readVarInt();
        if (size < 0 || size > PAGE) throw new DecoderException("Invalid cargo page");
        int[] entries = new int[size];
        for (int i = 0; i < size; i++) {
            int entry = in.readVarInt();
            if ((entry >>> 4) >= 131072 || (entry & 15) > 8) throw new DecoderException("Invalid cargo appearance");
            entries[i] = entry;
        }
        return new StormCargo(id, reset, entries);
    });

    @Override public Type<StormCargo> type() { return TYPE; }
    public static void install(Consumer<StormCargo> handler) { CLIENT.install(handler); }
    public static void handle(StormCargo packet, IPayloadContext context) {
        context.enqueueWork(() -> CLIENT.dispatch(packet));
    }

    // Same order as the cargo strip in ParticleAtlas. First five are cubes.
    static int appearance(Item item) {
        if (item == Items.COBBLESTONE) return 1;
        if (item == Items.GRAVEL) return 2;
        if (item == Items.SAND) return 3;
        if (item == Items.GLASS) return 4;
        if (item == Items.AMETHYST_BLOCK) return 5;
        if (item == Items.IRON_NUGGET) return 6;
        if (item == Items.FLINT) return 7;
        if (item == Items.CLAY_BALL) return 8;
        return 0;
    }
}
