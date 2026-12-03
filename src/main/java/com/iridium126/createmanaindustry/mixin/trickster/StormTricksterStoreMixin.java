package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTricksterStorage;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.spell.trick.entity.StoreEntityTrick;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = StoreEntityTrick.class, remap = false)
abstract class StormTricksterStoreMixin {
    @WrapOperation(method = "store", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;saveAsPassenger(Lnet/minecraft/nbt/CompoundTag;)Z"))
    private boolean cmi$seal(Entity entity, CompoundTag tag, Operation<Boolean> original) {
        return entity instanceof StormMemberProxy member
                ? StormTricksterStorage.seal(member, tag) : original.call(entity, tag);
    }

    @WrapOperation(method = "store", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;remove(Lnet/minecraft/world/entity/Entity$RemovalReason;)V"))
    private void cmi$remove(Entity entity, Entity.RemovalReason reason, Operation<Void> original) {
        if (entity instanceof StormMemberProxy member) member.removeMember(true);
        else original.call(entity, reason);
    }
}
