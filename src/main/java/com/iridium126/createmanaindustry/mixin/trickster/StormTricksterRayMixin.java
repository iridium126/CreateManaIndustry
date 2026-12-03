package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTrickster;
import com.iridium126.createmanaindustry.compat.trickster.StormTricksterQuery;
import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.fragment.BooleanFragment;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import dev.enjarai.trickster.spell.trick.raycast.RaycastEntityTrick;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

@Mixin(value = RaycastEntityTrick.class, remap = false)
abstract class StormTricksterRayMixin {
    @WrapMethod(method = "raycast(Ldev/enjarai/trickster/spell/SpellContext;Ljava/util/Optional;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Ljava/util/Optional;)Ljava/util/Optional;")
    private Optional<EntityFragment> cmi$rayContext(SpellContext context, Optional<Entity> from, Vec3 position,
            Vec3 direction, Optional<BooleanFragment> option, Operation<Optional<EntityFragment>> original) {
        return StormTricksterQuery.withContext(context, () -> original.call(context, from, position, direction, option));
    }

    @WrapOperation(method = "raycast(Lnet/minecraft/world/level/Level;Ljava/util/Optional;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;D)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
    private static List<Entity> cmi$ray(Level level, Entity except, AABB bounds, Predicate<? super Entity> filter,
            Operation<List<Entity>> original) {
        var entities = original.call(level, except, bounds, filter);
        var context = StormTricksterQuery.context();
        if (context == null || !(level instanceof ServerLevel server)) return entities;
        return StormInteractions.select(entities, server, StormTrickster.caster(context), bounds,
                entity -> (except == null || !entity.getUUID().equals(except.getUUID()))
                        && EntityFragment.isValidEntity(entity) && filter.test(entity));
    }
}
