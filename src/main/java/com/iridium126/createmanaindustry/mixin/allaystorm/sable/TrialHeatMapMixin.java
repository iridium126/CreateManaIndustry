package com.iridium126.createmanaindustry.mixin.allaystorm.sable;

import com.iridium126.createmanaindustry.content.allaystorm.StormSableBodies;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.plot.heat.SubLevelHeatMapManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Suspended copper platforms belong to the same Jigsaw assembly. Skip only
 * Sable's split bookkeeping and flood fill, including after a plot reload. */
@Mixin(SubLevelHeatMapManager.class)
abstract class TrialHeatMapMixin {
    @Shadow @Final private ServerSubLevel subLevel;

    @Inject(method = {"onSolidAdded", "onSolidRemoved", "tick"}, at = @At("HEAD"), cancellable = true)
    private void cmi$keepChamberTogether(CallbackInfo ci) {
        if (StormSableBodies.chamber(subLevel)) ci.cancel();
    }
}
