package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTrickster;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.spell.SpellContext;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.UUID;

@Mixin(targets = "dev.enjarai.trickster.spell.fragment.storage.StorageSource$Entity", remap = false)
abstract class StormTricksterInventoryMixin {
    @WrapOperation(method = {"getStorage", "getPosition"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getEntity(Ljava/util/UUID;)Lnet/minecraft/world/entity/Entity;"))
    private Entity cmi$inventoryMember(ServerLevel level, UUID uuid, Operation<Entity> original, SpellContext context) {
        var entity = original.call(level, uuid);
        if (entity != null) return entity;
        var member = StormTrickster.resolve(context, level, uuid);
        if (member != null) member.retainState();
        return member;
    }
}
