package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTrickster;
import com.iridium126.createmanaindustry.compat.trickster.StormTricksterQuery;
import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.fragment.VectorFragment;
import dev.enjarai.trickster.spell.trick.entity.BlockFindEntityTrick;
import dev.enjarai.trickster.spell.trick.entity.RangeFindEntityTrick;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.Comparator;
import java.util.function.Predicate;

@Mixin(value = {BlockFindEntityTrick.class, RangeFindEntityTrick.class}, remap = false)
abstract class StormTricksterFindMixin {
    private static final String QUERY = "Lnet/minecraft/server/level/ServerLevel;getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;Ljava/util/List;I)V";

    @WrapOperation(method = "*", at = @At(value = "INVOKE", target = QUERY))
    private void cmi$find(ServerLevel level, EntityTypeTest<Entity, Entity> type, AABB bounds,
            Predicate<Entity> filter, List<Entity> entities, int limit, Operation<Void> original,
            SpellContext context, VectorFragment position) {
        original.call(level, type, bounds, filter, entities, limit);
        // The native predicate also requires registration in the world UUID lookup.
        // GPU members have the other properties the predicate tests, but use a separate lookup.
        if (limit == 1 && !entities.isEmpty()) return;
        var virtual = StormInteractions.select(List.of(), level, StormTrickster.caster(context), bounds,
                entity -> limit != 1 || entity.blockPosition().equals(position.toBlockPos()));
        // The type/radius/invisibility test is applied to GPU candidates below by the
        // native predicate after making its UUID existence check use the query context.
        for (Entity candidate : virtual) {
            if (StormTricksterQuery.withCandidate(candidate, () -> filter.test(candidate))) entities.add(candidate);
            if (limit == 1 && !entities.isEmpty()) break;
        }
        if (entities.size() > limit) {
            var point = position.vector();
            entities.sort(Comparator.comparingDouble(entity -> entity.position().distanceToSqr(point.x(), point.y(), point.z())));
            entities.subList(limit, entities.size()).clear();
        }
    }

    @WrapOperation(method = "*", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;getEntity(Ljava/util/UUID;)Lnet/minecraft/world/entity/Entity;"))
    private static Entity cmi$lookup(ServerLevel level, java.util.UUID uuid, Operation<Entity> original) {
        var candidate = StormTricksterQuery.candidate();
        return candidate != null && candidate.getUUID().equals(uuid) ? candidate : original.call(level, uuid);
    }
}
