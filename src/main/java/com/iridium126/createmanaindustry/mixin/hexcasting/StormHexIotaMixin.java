package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.casting.iota.EntityIota;
import com.iridium126.createmanaindustry.compat.hexcasting.StormHexContext;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = EntityIota.class, remap = false)
abstract class StormHexIotaMixin {
    @ModifyReturnValue(method = "getEntity", at = @At("RETURN"))
    private Entity cmi$resolve(Entity found, ServerLevel level) {
        return found != null ? found : StormHexContext.resolve(level, ((EntityIota) (Object) this).getEntityId());
    }

    @WrapMethod(method = "isTruthy(Lat/petrak/hexcasting/api/casting/eval/CastingEnvironment;)Z", require = 0)
    private boolean cmi$truth(CastingEnvironment env, Operation<Boolean> original) {
        return StormHexContext.with(env, () -> original.call(env));
    }
}
