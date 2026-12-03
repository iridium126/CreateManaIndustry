package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.mod.HexConfig;
import at.petrak.hexcasting.api.mod.HexTags;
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

@Mixin(targets = "at.petrak.hexcasting.common.casting.actions.spells.great.OpTeleport$Spell", remap = false)
abstract class StormHexTeleportMixin {
    @Shadow @Final private Entity teleportee;
    @Shadow @Final private Vec3 delta;

    @Inject(method = "cast(Lat/petrak/hexcasting/api/casting/eval/CastingEnvironment;)V", at = @At("HEAD"), cancellable = true)
    private void cmi$teleport(CastingEnvironment env, CallbackInfo ci) {
        if (!(teleportee instanceof StormMemberProxy proxy)) return;
        ci.cancel();
        var member = StormHexContext.inRange(env, proxy);
        if (member == null || member.getType().is(HexTags.Entities.CANNOT_TELEPORT)
                || !HexConfig.server().canTeleportInThisDimension(env.getWorld().dimension())) return;
        var target = member.position().add(delta);
        if (env.isVecInWorld(target) && env.isVecInWorld(target.add(0, -1, 0)))
            member.teleportMember(StormHexContext.source(env), target);
    }
}
