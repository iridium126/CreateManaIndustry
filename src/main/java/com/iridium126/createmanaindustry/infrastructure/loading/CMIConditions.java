package com.iridium126.createmanaindustry.infrastructure.loading;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import com.iridium126.createmanaindustry.CreateManaIndustry;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/** Datapack conditions owned by this mod. */
public final class CMIConditions {
    private static final DeferredRegister<MapCodec<? extends ICondition>> CONDITION_CODECS =
        DeferredRegister.create(NeoForgeRegistries.Keys.CONDITION_CODECS, CreateManaIndustry.MODID);

    static {
        CONDITION_CODECS.register("optional_mod", () -> OptionalModCondition.CODEC);
    }

    public static void register(IEventBus modEventBus) {
        CONDITION_CODECS.register(modEventBus);
    }

    private CMIConditions() {}

    /**
     * Generic optional-integration gate: a mod without a registered minimum is
     * accepted when present, while versioned integrations behave exactly like
     * an absent mod below {@link OptionalModVersions}' minimum.
     */
    public record OptionalModCondition(String modid) implements ICondition {
        public static final MapCodec<OptionalModCondition> CODEC = RecordCodecBuilder.mapCodec(instance ->
            instance.group(
                Codec.STRING.fieldOf("modid").forGetter(OptionalModCondition::modid)
            ).apply(instance, OptionalModCondition::new));

        @Override
        public boolean test(IContext context) {
            var requirement = OptionalModVersions.forModId(modid);
            return requirement != null ? OptionalModVersions.active(requirement) : ModList.get().isLoaded(modid);
        }

        @Override
        public MapCodec<? extends ICondition> codec() {
            return CODEC;
        }
    }
}
