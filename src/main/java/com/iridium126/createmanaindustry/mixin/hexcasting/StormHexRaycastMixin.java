package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.common.casting.actions.raycast.OpEntityRaycast;
import com.iridium126.createmanaindustry.compat.hexcasting.StormHexContext;
import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.function.Predicate;

@Mixin(value = OpEntityRaycast.class, remap = false)
abstract class StormHexRaycastMixin {
    @WrapOperation(method = "getEntityHitResult", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
    private List<Entity> cmi$ray(Level level, Entity except, AABB bounds, Predicate<? super Entity> filter,
            Operation<List<Entity>> original) {
        var entities = original.call(level, except, bounds, filter);
        var env = StormHexContext.environment();
        if (env == null || !(level instanceof ServerLevel server)) return entities;
        return StormInteractions.select(entities, server, env.getCastingEntity(), bounds, entity -> filter.test(entity) && env.isEntityInRange(entity));
    }
}
