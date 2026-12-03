package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlockItem;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Allay.class)
abstract class AllayBurnerCaptureMixin {
    @Inject(method = "mobInteract", at = @At("HEAD"), cancellable = true)
    private void cmi$captureBeforeItemOffer(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        var stack = player.getItemInHand(hand);
        if (stack.getItem() instanceof AllayBurnerBlockItem burner) {
            var result = burner.interactLivingEntity(stack, player, (Allay) (Object) this, hand);
            if (result != InteractionResult.PASS) cir.setReturnValue(result);
        }
    }
}
