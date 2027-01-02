package com.iridium126.createmanaindustry.mixin.allaystorm.sable;

import com.iridium126.createmanaindustry.content.allaystorm.StormSableBodies;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ServerSubLevelContainer.class, remap = false)
abstract class StormGeodeRemovalMixin {
    @Inject(method = "removeSubLevel(IILdev/ryanhcode/sable/sublevel/storage/SubLevelRemovalReason;)V",
            at = @At("HEAD"))
    private void cmi$releaseGeode(int x, int z, SubLevelRemovalReason reason, CallbackInfo callback) {
        var self = (ServerSubLevelContainer) (Object) this;
        if (self.getSubLevel(x, z) instanceof ServerSubLevel sub) StormSableBodies.removed(self.getLevel(), sub, reason);
    }
}

