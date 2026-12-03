package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormFleckPosition;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.fleck.FleckPosition;
import dev.enjarai.trickster.fleck.SpellFleck;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.SpellPart;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import dev.enjarai.trickster.spell.fragment.NumberFragment;
import dev.enjarai.trickster.spell.trick.fleck.EntityHeadSpellFleckTrick;
import dev.enjarai.trickster.spell.trick.fleck.EntitySpellFleckTrick;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Optional;

@Mixin(value = {EntitySpellFleckTrick.class, EntityHeadSpellFleckTrick.class}, remap = false)
abstract class StormTricksterFleckMixin {
    @WrapOperation(method = "run", at = @At(value = "NEW", target =
            "(Ldev/enjarai/trickster/fleck/FleckPosition;Lorg/joml/Vector3fc;Ldev/enjarai/trickster/spell/SpellPart;Ljava/util/Optional;Ljava/util/Optional;)Ldev/enjarai/trickster/fleck/SpellFleck;"))
    private SpellFleck cmi$place(FleckPosition position, Vector3fc facing, SpellPart spell, Optional<Float> scale,
            Optional<Float> roll, Operation<SpellFleck> original, SpellContext context, NumberFragment id, EntityFragment target) {
        if (target.getEntity(context).orElse(null) instanceof StormMemberProxy member)
            position = StormFleckPosition.replace(position, member);
        return original.call(position, facing, spell, scale, roll);
    }
}
