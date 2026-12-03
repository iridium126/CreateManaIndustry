package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import com.iridium126.createmanaindustry.compat.hexcasting.StormHexContext;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "at.petrak.hexcasting.common.casting.actions.spells.OpAddMotion$Spell", remap = false)
abstract class StormHexAddMotionMixin {
    @Shadow @Final private Entity target;
    @Shadow @Final private Vec3 motion;

    @Inject(method = "cast(Lat/petrak/hexcasting/api/casting/eval/CastingEnvironment;)V", at = @At("HEAD"), cancellable = true)
    private void cmi$push(CastingEnvironment env, CallbackInfo ci) {
        if (!(target instanceof StormMemberProxy proxy)) return;
        ci.cancel();
        var member = StormHexContext.inRange(env, proxy);
        if (member != null) member.addMemberMotion(StormHexContext.source(env), motion);
    }
}
