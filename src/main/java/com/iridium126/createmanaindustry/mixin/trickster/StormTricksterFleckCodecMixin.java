package com.iridium126.createmanaindustry.mixin.trickster;

import com.iridium126.createmanaindustry.compat.trickster.StormFleckPosition;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.enjarai.trickster.fleck.FleckPosition;
import io.wispforest.endec.StructEndec;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.HashMap;
import java.util.Map;

@Mixin(value = FleckPosition.class, remap = false)
interface StormTricksterFleckCodecMixin {
    @ModifyExpressionValue(method = "<clinit>", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;of(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/util/Map;"))
    private static Map<ResourceLocation, StructEndec<? extends FleckPosition>> cmi$addStormPosition(
            Map<ResourceLocation, StructEndec<? extends FleckPosition>> vanilla) {
        var codecs = new HashMap<>(vanilla);
        codecs.put(StormFleckPosition.ID, StormFleckPosition.ENDEC);
        return Map.copyOf(codecs);
    }
}
