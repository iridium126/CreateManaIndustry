package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionProjectileHit;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCollision;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractArrow.class)
abstract class PartitionArrowMixin {
    @Unique private static final EntityDataAccessor<Optional<UUID>> CMI_PARTITION_ANCHOR =
            SynchedEntityData.defineId(AbstractArrow.class, EntityDataSerializers.OPTIONAL_UUID);
    @Shadow protected boolean inGround;
    @Shadow protected int inGroundTime;

    @Inject(method = "defineSynchedData", at = @At("TAIL"))
    private void cmi$defineAnchor(SynchedEntityData.Builder builder, CallbackInfo callback) {
        builder.define(CMI_PARTITION_ANCHOR, Optional.empty());
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;clip(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
    private BlockHitResult cmi$partitionTrace(Level level, ClipContext context, Operation<BlockHitResult> original,
            @Share("cmi$boundary") LocalRef<PartitionProjectileHit> boundary) {
        BlockHitResult terrain = original.call(level, context);
        if (!PartitionManager.active(level)) return terrain;
        var arrow = (AbstractArrow) (Object) this;
        Vec3 from = arrow.position();
        var hit = PartitionProjectileHit.nearer(arrow, from, from.add(arrow.getDeltaMovement()), terrain);
        if (hit instanceof PartitionProjectileHit wall) boundary.set(wall);
        return hit;
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/AbstractArrow;findHitEntity(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/EntityHitResult;"))
    private EntityHitResult cmi$partitionEntityPriority(AbstractArrow arrow, Vec3 from, Vec3 to, Operation<EntityHitResult> original,
            @Share("cmi$boundary") LocalRef<PartitionProjectileHit> boundary,
            @Local(ordinal = 0) LocalRef<HitResult> current) {
        EntityHitResult hit = original.call(arrow, from, to);
        if (boundary.get() == null) return hit;
        if (hit != null && from.distanceToSqr(hit.getLocation()) < from.distanceToSqr(to)) return hit;
        // Vanilla clears the block result when continuing the loop after a piercing hit.
        current.set(boundary.get());
        return null;
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/AbstractArrow;shouldFall()Z"))
    private boolean cmi$heldByPartition(AbstractArrow arrow, Operation<Boolean> original) {
        return arrow.getEntityData().get(CMI_PARTITION_ANCHOR).isEmpty() && original.call(arrow);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void cmi$updateAnchor(CallbackInfo callback) {
        var arrow = (AbstractArrow) (Object) this;
        var data = arrow.getEntityData();
        var anchor = data.get(CMI_PARTITION_ANCHOR);
        if (anchor.isEmpty()) return;
        if (arrow.isNoPhysics() || !arrow.level().isClientSide() && !PartitionCollision.hasBarrier(arrow.level(), anchor.get())) {
            if (!arrow.level().isClientSide()) data.set(CMI_PARTITION_ANCHOR, Optional.empty());
            inGround = false;
            inGroundTime = 0;
        } else {
            inGround = true;
        }
    }

    @Inject(method = "onHitBlock", at = @At("HEAD"))
    private void cmi$anchorAtImpact(BlockHitResult hit, CallbackInfo callback) {
        if (hit instanceof PartitionProjectileHit wall)
            ((AbstractArrow) (Object) this).getEntityData().set(CMI_PARTITION_ANCHOR, Optional.of(wall.boundary().field()));
    }

    @WrapOperation(method = "onHitBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/AbstractArrow;hitBlockEnchantmentEffects(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/BlockHitResult;Lnet/minecraft/world/item/ItemStack;)V"))
    private void cmi$skipRealBlockEnchantment(AbstractArrow arrow, net.minecraft.server.level.ServerLevel level,
            BlockHitResult hit, net.minecraft.world.item.ItemStack stack, Operation<Void> original) {
        if (!(hit instanceof PartitionProjectileHit)) original.call(arrow, level, hit, stack);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void cmi$writeAnchor(CompoundTag tag, CallbackInfo callback) {
        var anchor = ((AbstractArrow) (Object) this).getEntityData().get(CMI_PARTITION_ANCHOR);
        anchor.ifPresent(id -> tag.putUUID("cmiPartitionAnchor", id));
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void cmi$readAnchor(CompoundTag tag, CallbackInfo callback) {
        if (tag.hasUUID("cmiPartitionAnchor"))
            ((AbstractArrow) (Object) this).getEntityData().set(CMI_PARTITION_ANCHOR, Optional.of(tag.getUUID("cmiPartitionAnchor")));
    }
}
