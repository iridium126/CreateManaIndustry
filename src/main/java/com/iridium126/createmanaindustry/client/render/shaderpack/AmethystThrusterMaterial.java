package com.iridium126.createmanaindustry.client.render.shaderpack;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import java.util.Map;
import net.irisshaders.iris.shaderpack.materialmap.BlockRenderType;
import net.irisshaders.iris.shaderpack.materialmap.NamespacedId;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Gives the thruster the effective material of budding amethyst in the current pack. */
public final class AmethystThrusterMaterial {
    private static final NamespacedId BUDDING_ITEM = new NamespacedId("minecraft", "budding_amethyst");
    private static final NamespacedId THRUSTER_ITEM = new NamespacedId("createmanaindustry", "amethyst_thruster");

    private AmethystThrusterMaterial() {}

    /** Iris has just resolved the mutable state map, including tag precedence. */
    public static void inheritStates(Object2IntMap<BlockState> ids, Block thruster) {
        BlockState donor = Blocks.BUDDING_AMETHYST.defaultBlockState();
        boolean hasId = ids.containsKey(donor);
        int id = ids.getInt(donor);
        for (BlockState state : thruster.getStateDefinition().getPossibleStates()) {
            if (hasId) ids.put(state, id);
            else ids.removeInt(state);
        }
    }

    public static Map<Block, BlockRenderType> inheritLayer(Map<Block, BlockRenderType> layers, Block thruster) {
        BlockRenderType layer = layers.get(Blocks.BUDDING_AMETHYST);
        if (layers.get(thruster) == layer) return layers;
        var result = new Reference2ReferenceOpenHashMap<>(layers);
        if (layer == null) result.remove(thruster);
        else result.put(thruster, layer);
        return result;
    }

    public static Object2IntMap<NamespacedId> inheritItem(Object2IntMap<NamespacedId> ids) {
        boolean hasId = ids.containsKey(BUDDING_ITEM);
        int id = ids.getInt(BUDDING_ITEM);
        if (ids.containsKey(THRUSTER_ITEM) == hasId && ids.getInt(THRUSTER_ITEM) == id) return ids;
        var result = new Object2IntOpenHashMap<>(ids);
        result.defaultReturnValue(ids.defaultReturnValue());
        if (hasId) result.put(THRUSTER_ITEM, id);
        else result.removeInt(THRUSTER_ITEM);
        return result;
    }
}
