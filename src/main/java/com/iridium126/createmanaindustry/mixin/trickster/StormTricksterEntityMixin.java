package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTrickster;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Optional;
import java.util.UUID;

@Mixin(value = EntityFragment.class, remap = false)
abstract class StormTricksterEntityMixin {
    @Shadow public abstract UUID uuid();

    @ModifyReturnValue(method = "getEntity(Ldev/enjarai/trickster/spell/SpellContext;)Ljava/util/Optional;", at = @At("RETURN"))
    private Optional<Entity> cmi$resolveMember(Optional<Entity> found, SpellContext context) {
        return found.or(() -> Optional.ofNullable(StormMemberProxy.resolveSpell(
                context.source().getWorld(), StormTrickster.source(context), uuid())).filter(EntityFragment::isValidEntity));
    }
}
