package com.iridium126.createmanaindustry.mixin.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.nbt.CompoundTag;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;

@Mixin(Projectile.class)
abstract class StormProjectileMixin implements StormInteractions.ProjectileAccess {
    @Unique private UUID cmi$player;
    @Unique private boolean cmi$ownerSet;
    @Unique private Object2IntOpenHashMap<UUID> cmi$piercedMembers;

    // Vanilla tracks piercing exclusions by the runtime entity ID. Preserve those IDs
    // only for hit members, keyed by full storm identity across punctures and generations.
    @Override public void cmi$restorePiercingId(StormMemberProxy proxy) {
        int id = cmi$piercedMembers == null ? 0 : cmi$piercedMembers.getInt(proxy.getUUID());
        if (id != 0) proxy.setId(id);
    }

    @Override public void cmi$rememberPiercingId(StormMemberProxy proxy) {
        if (cmi$piercedMembers == null) cmi$piercedMembers = new Object2IntOpenHashMap<>();
        cmi$piercedMembers.put(proxy.getUUID(), proxy.getId());
    }

    @Override public UUID cmi$launchPlayer() {
        return cmi$ownerSet ? cmi$player : StormInteractions.player(((Projectile) (Object) this).getOwner());
    }

    @Override public void cmi$spellPlayer(UUID player) {
        cmi$ownerSet = true;
        cmi$player = player;
    }

    @Inject(method = "setOwner", at = @At("HEAD"))
    private void cmi$recordOwner(Entity owner, CallbackInfo ci) {
        if (!cmi$ownerSet && owner != null) {
            cmi$ownerSet = true;
            cmi$player = StormInteractions.player(owner);
        }
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void cmi$saveOwner(CompoundTag tag, CallbackInfo ci) {
        tag.putBoolean("CmiStormLaunchSource", cmi$ownerSet);
        if (cmi$player != null) tag.putUUID("CmiStormLaunchPlayer", cmi$player);
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void cmi$readOwner(CompoundTag tag, CallbackInfo ci) {
        cmi$ownerSet = tag.getBoolean("CmiStormLaunchSource");
        cmi$player = tag.hasUUID("CmiStormLaunchPlayer") ? tag.getUUID("CmiStormLaunchPlayer") : null;
    }

    @WrapMethod(method = "hitTargetOrDeflectSelf")
    private ProjectileDeflection cmi$impact(HitResult hit, Operation<ProjectileDeflection> original) {
        var projectile = (Projectile) (Object) this;
        if (!(projectile.level() instanceof ServerLevel) || hit.getType() == HitResult.Type.MISS)
            return original.call(hit);
        StormMemberProxy direct = hit instanceof EntityHitResult entityHit && entityHit.getEntity() instanceof StormMemberProxy proxy
                ? proxy : null;
        return StormInteractions.duringImpact(projectile, direct, () -> original.call(hit));
    }
}
