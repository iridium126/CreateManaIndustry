package com.iridium126.createmanaindustry.compat.trickster;

import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.cca.ModEntityComponents;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.UUID;

public final class StormTrickster {
    private StormTrickster() {}

    public static UUID source(SpellContext context) {
        return context.source().getPlayer().map(Entity::getUUID).orElse(null);
    }

    public static Entity caster(SpellContext context) {
        return context.source().getPlayer().orElse(null);
    }

    public static StormMemberProxy resolve(SpellContext context, ServerLevel level, UUID id) {
        var member = StormMemberProxy.resolve(level, source(context), id);
        return member != null && EntityFragment.isValidEntity(member) ? member : null;
    }

    public static void tick(StormMemberProxy member, boolean freshPose) {
        ModEntityComponents.GRACE.get(member).serverTick();
        ModEntityComponents.SCALE.get(member).tick();
        ModEntityComponents.WEIGHT.get(member).tick();
        member.refreshMemberDimensions();
        if (freshPose) ModEntityComponents.DISPLACEMENT.get(member).serverTick();
    }

    public static float weight(StormMemberProxy member) {
        return (float) ModEntityComponents.WEIGHT.get(member).getWeight();
    }

    public static boolean hasState(StormMemberProxy member) {
        return ModEntityComponents.SCALE.get(member).getScale() != 1 || weight(member) != 1
                || ModEntityComponents.DISPLACEMENT.get(member).getAvailableSlots() < dev.enjarai.trickster.cca.DisplacementComponent.MAX_BURST;
    }
}
