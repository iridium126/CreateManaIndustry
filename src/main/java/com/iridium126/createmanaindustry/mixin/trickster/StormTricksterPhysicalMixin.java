package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.cca.GraceComponent;
import dev.enjarai.trickster.spell.fragment.NumberFragment;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import dev.enjarai.trickster.spell.trick.entity.ChangeWeightTrick;
import dev.enjarai.trickster.spell.trick.entity.SetScaleTrick;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Optional;

@Mixin(value = {ChangeWeightTrick.class, SetScaleTrick.class}, remap = false)
abstract class StormTricksterPhysicalMixin {
    @WrapOperation(method = "*", at = @At(value = "INVOKE", target =
            "Ldev/enjarai/trickster/spell/fragment/EntityFragment;getEntity(Ldev/enjarai/trickster/spell/SpellContext;)Ljava/util/Optional;"))
    private Optional<Entity> cmi$keepState(EntityFragment target, SpellContext context, Operation<Optional<Entity>> original) {
        var entity = original.call(target, context);
        if (entity.orElse(null) instanceof StormMemberProxy member) member.retainState();
        return entity;
    }

    @WrapOperation(method = {"set", "change(Ldev/enjarai/trickster/spell/SpellContext;Ldev/enjarai/trickster/spell/fragment/EntityFragment;Ldev/enjarai/trickster/spell/fragment/NumberFragment;)Ldev/enjarai/trickster/spell/fragment/EntityFragment;"}, at = @At(value = "INVOKE",
            target = "Ldev/enjarai/trickster/cca/GraceComponent;triggerGrace(Ljava/lang/String;I)V"))
    private void cmi$publishState(GraceComponent grace, String id, int ticks, Operation<Void> original,
            SpellContext context, EntityFragment target, NumberFragment value) {
        original.call(grace, id, ticks);
        if (target.getEntity(context).orElse(null) instanceof StormMemberProxy member) {
            member.refreshMemberDimensions();
            member.retainState();
        }
    }
}
