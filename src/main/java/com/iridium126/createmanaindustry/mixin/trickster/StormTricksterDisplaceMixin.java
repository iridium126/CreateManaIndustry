package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormTrickster;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.fragment.DisplaceFragment;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.UUID;

@Mixin(value = DisplaceFragment.class, remap = false)
abstract class StormTricksterDisplaceMixin {
    @Shadow public abstract UUID entityId();
    @Shadow public abstract ResourceKey<Level> sourceWorld();

    @Inject(method = "getEntity", at = @At("HEAD"), cancellable = true)
    private void cmi$missingLevel(SpellContext context, CallbackInfoReturnable<Optional<Entity>> found) {
        if (context.source().getWorld().getServer().getLevel(sourceWorld()) == null) found.setReturnValue(Optional.empty());
    }

    @ModifyReturnValue(method = "getEntity", at = @At("RETURN"))
    private Optional<Entity> cmi$resolve(Optional<Entity> found, SpellContext context) {
        if (found.isPresent()) return found;
        var level = context.source().getWorld().getServer().getLevel(sourceWorld());
        return level == null ? found : Optional.ofNullable(StormTrickster.resolve(context, level, entityId()));
    }

    @Inject(method = "fromEntity", at = @At("HEAD"))
    private static void cmi$keepReferences(Entity entity, CallbackInfoReturnable<Optional<DisplaceFragment>> result) {
        if (entity instanceof StormMemberProxy member) member.retainState();
    }
}
