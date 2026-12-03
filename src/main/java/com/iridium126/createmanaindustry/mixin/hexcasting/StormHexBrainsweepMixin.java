package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.mod.HexTags;
import at.petrak.hexcasting.common.recipe.BrainsweepRecipe;
import com.iridium126.createmanaindustry.compat.hexcasting.StormHexContext;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "at.petrak.hexcasting.common.casting.actions.spells.great.OpBrainsweep$Spell", remap = false)
abstract class StormHexBrainsweepMixin {
    @Shadow @Final private BlockPos pos;
    @Shadow @Final private Mob sacrifice;
    @Shadow @Final private BrainsweepRecipe recipe;

    @Inject(method = "cast(Lat/petrak/hexcasting/api/casting/eval/CastingEnvironment;)V", at = @At("HEAD"), cancellable = true)
    private void cmi$consume(CastingEnvironment env, CallbackInfo ci) {
        if (!(sacrifice instanceof StormMemberProxy proxy)) return;
        ci.cancel();
        var member = StormHexContext.inRange(env, proxy);
        var level = env.getWorld();
        if (member == null || !env.canEditBlockAt(pos) || member.getType().is(HexTags.Entities.NO_BRAINSWEEPING)) return;
        var state = level.getBlockState(pos);
        if (!recipe.matches(state, member, level)) return;
        if (member.consume(() -> level.setBlockAndUpdate(pos, BrainsweepRecipe.copyProperties(state, recipe.result())))) {
            level.playSound(null, member.getX(), member.getY(), member.getZ(), SoundEvents.ALLAY_DEATH, SoundSource.AMBIENT, .8f, 1);
            level.playSound(null, member.getX(), member.getY(), member.getZ(), SoundEvents.PLAYER_LEVELUP, SoundSource.AMBIENT, .5f, .8f);
        }
    }
}
