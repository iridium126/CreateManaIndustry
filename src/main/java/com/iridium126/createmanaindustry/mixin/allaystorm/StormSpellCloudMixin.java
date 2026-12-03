package com.iridium126.createmanaindustry.mixin.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

@Mixin(AreaEffectCloud.class)
abstract class StormSpellCloudMixin {
    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getEntitiesOfClass(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"))
    private List<LivingEntity> cmi$area(Level level, Class<LivingEntity> type, AABB area, Operation<List<LivingEntity>> original) {
        var found = original.call(level, type, area);
        return level instanceof ServerLevel server ? StormInteractions.spellArea(found, server,
                (Entity) (Object) this, area, ignored -> true, type) : found;
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;addEffect(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean cmi$lasting(LivingEntity entity, MobEffectInstance effect, Entity cloud, Operation<Boolean> original) {
        return entity instanceof StormMemberProxy member
                ? member.changeMember(StormInteractions.spellSource(cloud), () -> original.call(entity, effect, cloud))
                : original.call(entity, effect, cloud);
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/effect/MobEffect;applyInstantenousEffect(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/LivingEntity;ID)V"))
    private void cmi$instant(MobEffect effect, Entity cloud, Entity owner, LivingEntity entity, int strength,
            double factor, Operation<Void> original) {
        if (entity instanceof StormMemberProxy member) {
            member.changeMember(StormInteractions.spellSource(cloud), () -> original.call(effect, cloud, owner, entity, strength, factor));
        } else original.call(effect, cloud, owner, entity, strength, factor);
    }
}
