package com.iridium126.createmanaindustry.mixin.vanilla;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Kind;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.behavior.warden.SonicBoom;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SonicBoom.class)
abstract class PartitionSonicBoomMixin {
    @WrapOperation(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/monster/warden/Warden;J)V",
            at = @At(value = "INVOKE", target = "Ljava/util/Optional;ifPresent(Ljava/util/function/Consumer;)V", ordinal = 1))
    private void cmi$partitionSonicBoom(Optional<LivingEntity> candidate, Consumer<LivingEntity> vanilla,
            Operation<Void> original, ServerLevel level, Warden warden, long tick) {
        if (!PartitionManager.active(level)) {
            original.call(candidate, vanilla);
            return;
        }
        original.call(candidate, (Consumer<LivingEntity>) target -> {
            Vec3 origin = warden.position().add(warden.getAttachments().get(EntityAttachment.WARDEN_CHEST, 0, warden.getYRot()));
            Vec3 offset = target.getEyePosition().subtract(origin);
            double targetDistance = offset.length();
            Vec3 direction = offset.normalize();
            int end = Mth.floor(targetDistance) + 6;
            var hit = PartitionManager.firstHit(level, origin, origin.add(direction.scale(end)));
            if (hit == null) {
                vanilla.accept(target);
                return;
            }
            double limit = hit.fraction() * end;
            for (int i = 1; i < limit; i++) {
                Vec3 point = origin.add(direction.scale(i));
                level.sendParticles(ParticleTypes.SONIC_BOOM, point.x, point.y, point.z, 1, 0, 0, 0, 0);
            }
            warden.playSound(SoundEvents.WARDEN_SONIC_BOOM, 3, 1);
            PartitionCombat.impact(level, hit, Kind.BEAM);
            if (limit > targetDistance + 1e-7 && target.hurt(level.damageSources().sonicBoom(warden), 10)) {
                double strength = 1 - target.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE);
                target.push(direction.x * strength * 2.5, direction.y * strength * .5, direction.z * strength * 2.5);
            }
        });
    }
}
