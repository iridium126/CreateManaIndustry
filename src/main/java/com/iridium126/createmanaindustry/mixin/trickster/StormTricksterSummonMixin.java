package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTrickster;
import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.trick.projectile.SummonArrowTrick;
import dev.enjarai.trickster.spell.trick.projectile.SummonDragonBreathTrick;
import dev.enjarai.trickster.spell.trick.projectile.SummonFireballTrick;
import dev.enjarai.trickster.spell.trick.projectile.SummonTntTrick;
import dev.enjarai.trickster.spell.trick.projectile.SummonWindChargeTrick;
import dev.enjarai.trickster.spell.trick.storm.SummonLightningTrick;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = {SummonArrowTrick.class, SummonDragonBreathTrick.class, SummonFireballTrick.class, SummonLightningTrick.class,
        SummonTntTrick.class, SummonWindChargeTrick.class}, remap = false)
abstract class StormTricksterSummonMixin {
    @WrapOperation(method = "*", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean cmi$markSpell(ServerLevel level, Entity entity, Operation<Boolean> original, SpellContext context) {
        StormInteractions.markSpellEntity(entity, StormTrickster.source(context));
        return original.call(level, entity);
    }
}
