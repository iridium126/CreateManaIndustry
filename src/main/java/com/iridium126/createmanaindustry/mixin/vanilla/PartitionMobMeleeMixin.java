package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Bee;
import net.minecraft.world.entity.animal.IronGolem;
import net.minecraft.world.entity.monster.Zoglin;
import net.minecraft.world.entity.monster.hoglin.Hoglin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin({Mob.class, Bee.class, IronGolem.class, Hoglin.class, Zoglin.class})
abstract class PartitionMobMeleeMixin {
    @Inject(method = "doHurtTarget", at = @At("HEAD"), cancellable = true)
    private void cmi$partitionMelee(Entity target, CallbackInfoReturnable<Boolean> callback) {
        if (PartitionCombat.melee((Entity) (Object) this, target)) callback.setReturnValue(false);
    }
}
