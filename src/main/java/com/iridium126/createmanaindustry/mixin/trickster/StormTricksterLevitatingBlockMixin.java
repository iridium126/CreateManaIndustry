package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import dev.enjarai.trickster.entity.LevitatingBlockEntity;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = LevitatingBlockEntity.class, remap = false)
abstract class StormTricksterLevitatingBlockMixin {
    @Shadow public abstract Entity getOwner();

    @Inject(method = "tick", at = @At("HEAD"))
    private void cmi$markBlock(CallbackInfo info) {
        Entity entity = (Entity) (Object) this;
        if (!entity.level().isClientSide() && !StormInteractions.isSpellEntity(entity))
            StormInteractions.markSpellEntity(entity, StormInteractions.player(getOwner()));
    }
}
