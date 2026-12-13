package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.api.casting.castables.SpellAction;
import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.casting.iota.Iota;
import at.petrak.hexcasting.common.casting.actions.spells.OpAddMotion;
import at.petrak.hexcasting.common.casting.actions.spells.great.OpBrainsweep;
import at.petrak.hexcasting.common.casting.actions.spells.great.OpTeleport;
import com.iridium126.createmanaindustry.compat.hexcasting.OpReturnMind;
import com.iridium126.createmanaindustry.compat.hexcasting.StormHexContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Mixin;

import java.util.List;

@Mixin(value = {OpAddMotion.class, OpTeleport.class, OpBrainsweep.class, OpReturnMind.class}, remap = false)
abstract class StormHexSpellScopeMixin {
    @WrapMethod(method = "execute(Ljava/util/List;Lat/petrak/hexcasting/api/casting/eval/CastingEnvironment;)Lat/petrak/hexcasting/api/casting/castables/SpellAction$Result;")
    private SpellAction.Result cmi$scope(List<Iota> args, CastingEnvironment env, Operation<SpellAction.Result> original) {
        return StormHexContext.with(env, () -> original.call(args, env));
    }
}
