package com.iridium126.createmanaindustry.braid.mixin;

import com.iridium126.createmanaindustry.braid.FeyflowerExport;
import net.minecraft.advancements.AdvancementRewards;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AdvancementRewards.class)
abstract class FeyflowerExportRewardsMixin {
    @Inject(method = "grant", at = @At("HEAD"), cancellable = true)
    private void cmi$skipRewardsInTemporaryExportWorld(ServerPlayer player, CallbackInfo callback) {
        // The exporter needs the world to render entries, but never keeps its
        // player. Its early login can trigger rewards before NeoForge loads loot modifiers.
        if (FeyflowerExport.isTemporaryWorld(player.server)) callback.cancel();
    }
}
