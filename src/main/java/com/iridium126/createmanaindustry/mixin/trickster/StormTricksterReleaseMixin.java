package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTricksterStorage;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import dev.enjarai.trickster.spell.fragment.VectorFragment;
import dev.enjarai.trickster.spell.trick.entity.ReleaseEntityTrick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

@Mixin(value = ReleaseEntityTrick.class, remap = false)
abstract class StormTricksterReleaseMixin {
    @Inject(method = "release", at = @At("HEAD"), cancellable = true)
    private void cmi$release(SpellContext context, VectorFragment position, CallbackInfoReturnable<Optional<EntityFragment>> result) {
        var player = context.source().getPlayer().orElse(null);
        if (player == null) return;
        var item = player.getOffhandItem();
        var token = StormTricksterStorage.token(item);
        if (token != null) result.setReturnValue(StormTricksterStorage.release(context, position, item, token));
    }
}
