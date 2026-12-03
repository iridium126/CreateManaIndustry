package com.iridium126.createmanaindustry.mixin.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.DragonFireball;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(DragonFireball.class)
abstract class StormSpellDragonBreathMixin {
    @WrapOperation(method = "onHit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean cmi$markCloud(Level level, Entity cloud, Operation<Boolean> original) {
        Entity shot = (Entity) (Object) this;
        if (StormInteractions.isSpellEntity(shot)) StormInteractions.markSpellEntity(cloud, StormInteractions.spellSource(shot));
        return original.call(level, cloud);
    }
}
