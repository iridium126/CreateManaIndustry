package com.iridium126.createmanaindustry.infrastructure.advancement;

import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.advancements.critereon.ContextAwarePredicate;
import net.minecraft.advancements.critereon.EntityPredicate;
import net.minecraft.advancements.critereon.SimpleCriterionTrigger;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;

/**
 * Shared no-condition criterion trigger. Each advancement trigger under the
 * mod namespace uses its own registry id with this codec; player conditions
 * remain available for future data-driven criteria.
 */
public final class SimpleCmiTrigger extends SimpleCriterionTrigger<SimpleCmiTrigger.Instance> {

    @Override
    public Codec<Instance> codec() {
        return Instance.CODEC;
    }

    public void trigger(ServerPlayer player) {
        if (player == null || player instanceof FakePlayer) {
            return;
        }
        super.trigger(player, instance -> true);
    }

    public record Instance(Optional<ContextAwarePredicate> player)
            implements SimpleCriterionTrigger.SimpleInstance {
        public static final Codec<Instance> CODEC = RecordCodecBuilder.create(
                inst -> inst.group(
                        EntityPredicate.ADVANCEMENT_CODEC.optionalFieldOf("player").forGetter(Instance::player)
                ).apply(inst, Instance::new));
    }
}
