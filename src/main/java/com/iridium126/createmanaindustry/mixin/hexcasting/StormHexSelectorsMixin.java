package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.casting.iota.Iota;
import at.petrak.hexcasting.common.casting.actions.selectors.OpGetEntitiesBy;
import at.petrak.hexcasting.common.casting.actions.selectors.OpGetEntityAt;
import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.function.Predicate;

@Mixin(value = {OpGetEntityAt.class, OpGetEntitiesBy.class}, remap = false)
abstract class StormHexSelectorsMixin {
    @WrapOperation(method = "execute", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
    private List<Entity> cmi$select(ServerLevel level, Entity except, AABB bounds, Predicate<? super Entity> filter,
            Operation<List<Entity>> original, List<Iota> args, CastingEnvironment env) {
        return StormInteractions.select(original.call(level, except, bounds, filter), level, env.getCastingEntity(), bounds, filter);
    }
}
