package com.iridium126.createmanaindustry.mixin.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.function.Predicate;

@Mixin(ProjectileUtil.class)
abstract class StormProjectileUtilMixin {
    private static final String SWEEP = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;";

    @WrapOperation(method = SWEEP, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
    private static List<Entity> cmi$sweep(Level level, Entity projectile, AABB box, Predicate<? super Entity> filter,
            Operation<List<Entity>> original, Level sweepLevel, Entity shot, Vec3 start, Vec3 end) {
        return StormInteractions.sweep(original.call(level, projectile, box, filter), projectile, box, start, end, filter);
    }

    @ModifyReturnValue(method = SWEEP, at = @At("RETURN"))
    private static EntityHitResult cmi$contact(EntityHitResult hit, Level level, Entity projectile, Vec3 start,
            Vec3 end, AABB bounds, Predicate<Entity> filter, float inflation) {
        return StormInteractions.withExactContact(hit, start, end, inflation);
    }
}
