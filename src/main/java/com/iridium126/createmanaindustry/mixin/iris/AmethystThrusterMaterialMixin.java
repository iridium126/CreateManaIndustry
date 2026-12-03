package com.iridium126.createmanaindustry.mixin.iris;

import com.iridium126.createmanaindustry.CMIBlocks;
import com.iridium126.createmanaindustry.client.render.shaderpack.AmethystThrusterMaterial;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.Map;
import net.irisshaders.iris.shaderpack.materialmap.BlockMaterialMapping;
import net.irisshaders.iris.shaderpack.materialmap.BlockRenderType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = BlockMaterialMapping.class, remap = false)
abstract class AmethystThrusterMaterialMixin {
    @ModifyReturnValue(method = "createBlockStateIdMap", at = @At("RETURN"))
    private static Object2IntMap<BlockState> cmi$thrusterStates(Object2IntMap<BlockState> ids) {
        if (CMIBlocks.AMETHYST_THRUSTER != null) {
            AmethystThrusterMaterial.inheritStates(ids, CMIBlocks.AMETHYST_THRUSTER.get());
        }
        return ids;
    }

    @ModifyReturnValue(method = "createBlockTypeMap", at = @At("RETURN"))
    private static Map<Block, BlockRenderType> cmi$thrusterLayer(Map<Block, BlockRenderType> layers) {
        return CMIBlocks.AMETHYST_THRUSTER == null ? layers
                : AmethystThrusterMaterial.inheritLayer(layers, CMIBlocks.AMETHYST_THRUSTER.get());
    }
}
