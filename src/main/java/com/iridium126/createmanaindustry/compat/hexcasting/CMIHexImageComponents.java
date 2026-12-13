package com.iridium126.createmanaindustry.compat.hexcasting;

import at.petrak.hexcasting.api.casting.eval.vm.ImageComponentType;
import at.petrak.hexcasting.common.lib.HexRegistries;
import com.iridium126.createmanaindustry.compat.trickster.casting.CastChainSnapshot;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.mojang.serialization.Codec;
import net.minecraft.network.codec.ByteBufCodecs;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** CMI-owned state in Hexcasting's persistent casting images. */
public final class CMIHexImageComponents {
    private static final DeferredRegister<ImageComponentType<?>> TYPES =
            DeferredRegister.create(HexRegistries.IMAGE_COMPONENT, CreateManaIndustry.MODID);

    // Chain identity and shared-fate state must survive staff patterns and circle jumps.
    public static final DeferredHolder<ImageComponentType<?>, ImageComponentType<CastChainSnapshot>> CAST_CHAIN =
            TYPES.register("cast_chain", () -> new ImageComponentType<>(CastChainSnapshot.CODEC, CastChainSnapshot.STREAM_CODEC, false));

    // Successful Return-the-Mind runs inside ONE cast. Transient: Hexcasting strips it
    // when the evaluation batch ends (one staff pattern, one trinket cast, one slate),
    // which is exactly the "一次施法" boundary.
    public static final DeferredHolder<ImageComponentType<?>, ImageComponentType<Integer>> RETURN_MIND_COUNT =
            TYPES.register("return_mind_count", () -> new ImageComponentType<>(Codec.INT, ByteBufCodecs.VAR_INT, true));

    private CMIHexImageComponents() {}

    public static void register(IEventBus bus) { TYPES.register(bus); }
}
