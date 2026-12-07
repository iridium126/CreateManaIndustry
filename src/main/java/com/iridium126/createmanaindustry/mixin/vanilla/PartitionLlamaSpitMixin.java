package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionProjectileHit;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.projectile.LlamaSpit;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LlamaSpit.class)
abstract class PartitionLlamaSpitMixin {
    @Inject(method = "tick", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/world/entity/projectile/LlamaSpit;hitTargetOrDeflectSelf(Lnet/minecraft/world/phys/HitResult;)Lnet/minecraft/world/entity/projectile/ProjectileDeflection;"),
            cancellable = true)
    private void cmi$stopAfterPartitionImpact(CallbackInfo callback, @Local HitResult hit) {
        if (hit instanceof PartitionProjectileHit) callback.cancel();
    }
}
