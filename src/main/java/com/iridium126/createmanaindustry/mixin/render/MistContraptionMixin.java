package com.iridium126.createmanaindustry.mixin.render;

import com.iridium126.createmanaindustry.client.render.mist.MistContraptions;
import com.simibubi.create.content.contraptions.Contraption;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=Contraption.class, remap=false)
public abstract class MistContraptionMixin {
    @Inject(method="invalidateColliders", at=@At("HEAD"))
    private void cmi$invalidateMist(CallbackInfo ci) {
        MistContraptions.invalidate((Contraption)(Object)this);
    }
}
