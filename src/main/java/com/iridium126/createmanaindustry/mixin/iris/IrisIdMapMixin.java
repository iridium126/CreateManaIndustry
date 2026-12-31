package com.iridium126.createmanaindustry.mixin.iris;

import java.nio.file.Path;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.iridium126.createmanaindustry.CMIBlocks;
import com.iridium126.createmanaindustry.client.render.shaderpack.AmethystThrusterMaterial;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.irisshaders.iris.helpers.StringPair;
import net.irisshaders.iris.shaderpack.IdMap;
import net.irisshaders.iris.shaderpack.materialmap.NamespacedId;
import net.irisshaders.iris.shaderpack.option.ShaderPackOptions;

/** Gives the amethyst thruster item the effective material of budding amethyst in the current pack. */
@Mixin(value = IdMap.class, remap = false)
public class IrisIdMapMixin {

	@Shadow(remap = false)
	@Final
	@Mutable
	private Object2IntMap<NamespacedId> itemIdMap;

	@Inject(method = "<init>(Ljava/nio/file/Path;Lnet/irisshaders/iris/shaderpack/option/ShaderPackOptions;Ljava/lang/Iterable;)V",
            at = @At("RETURN"))
	private void cmi$inheritAmethystThrusterItem(Path shaderPath, ShaderPackOptions shaderPackOptions,
		Iterable<StringPair> environmentDefines, CallbackInfo ci) {
		if (CMIBlocks.AMETHYST_THRUSTER != null) {
			itemIdMap = AmethystThrusterMaterial.inheritItem(itemIdMap);
		}
	}
}
