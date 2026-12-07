package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionProjectileHit;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ProjectileUtil.class)
abstract class PartitionProjectileQueryMixin {
    @WrapOperation(method = "getHitResult", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;clip(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
    private static BlockHitResult cmi$partitionTrace(Level level, ClipContext context, Operation<BlockHitResult> original,
            Vec3 from, Entity source, Predicate<Entity> filter, Vec3 delta,
            @Share("cmi$boundary") LocalRef<PartitionProjectileHit> boundary) {
        BlockHitResult terrain = original.call(level, context);
        if (!(source instanceof Projectile projectile)
                || !com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager.active(level)) return terrain;
        var hit = PartitionProjectileHit.nearer(projectile, from, from.add(delta), terrain);
        if (hit instanceof PartitionProjectileHit wall) boundary.set(wall);
        return hit;
    }

    @WrapOperation(method = "getHitResult", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/ProjectileUtil;getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)Lnet/minecraft/world/phys/EntityHitResult;"))
    private static EntityHitResult cmi$partitionEntityPriority(Level level, Entity source, Vec3 from, Vec3 to, AABB bounds,
            Predicate<Entity> filter, float margin, Operation<EntityHitResult> original,
            @Share("cmi$boundary") LocalRef<PartitionProjectileHit> boundary) {
        EntityHitResult hit = original.call(level, source, from, to, bounds, filter, margin);
        return boundary.get() != null && hit != null && from.distanceToSqr(hit.getLocation()) >= from.distanceToSqr(to)
                ? null : hit;
    }
}
