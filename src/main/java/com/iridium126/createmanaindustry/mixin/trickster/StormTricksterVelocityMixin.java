package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTrickster;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.trick.entity.AddVelocityTrick;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = AddVelocityTrick.class, remap = false)
abstract class StormTricksterVelocityMixin {
    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;push(DDD)V"))
    private void cmi$pushMember(Entity target, double x, double y, double z, Operation<Void> original, SpellContext context) {
        if (target instanceof StormMemberProxy member) member.addMemberMotion(StormTrickster.source(context), new Vec3(x, y, z));
        else original.call(target, x, y, z);
    }
}
