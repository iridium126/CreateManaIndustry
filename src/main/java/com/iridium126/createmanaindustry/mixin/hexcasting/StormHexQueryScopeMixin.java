package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.casting.iota.Iota;
import at.petrak.hexcasting.common.casting.actions.queryentity.OpEntityPos;
import at.petrak.hexcasting.common.casting.actions.queryentity.OpEntityVelocity;
import at.petrak.hexcasting.common.casting.actions.raycast.OpEntityRaycast;
import com.iridium126.createmanaindustry.compat.hexcasting.StormHexContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Mixin;

import java.util.List;

@Mixin(value = {OpEntityPos.class, OpEntityVelocity.class, OpEntityRaycast.class}, remap = false)
abstract class StormHexQueryScopeMixin {
    @WrapMethod(method = "execute(Ljava/util/List;Lat/petrak/hexcasting/api/casting/eval/CastingEnvironment;)Ljava/util/List;")
    private List<Iota> cmi$scope(List<Iota> args, CastingEnvironment env, Operation<List<Iota>> original) {
        return StormHexContext.with(env, () -> original.call(args, env));
    }
}
