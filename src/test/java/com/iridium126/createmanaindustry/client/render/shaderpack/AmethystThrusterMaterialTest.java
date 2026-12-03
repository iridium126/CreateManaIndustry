package com.iridium126.createmanaindustry.client.render.shaderpack;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.List;
import java.util.Map;
import net.irisshaders.iris.shaderpack.materialmap.BlockRenderType;
import net.irisshaders.iris.shaderpack.materialmap.NamespacedId;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AmethystThrusterMaterialTest {
    @Test
    void resolvedIdsAndLayerMatchTheDonorAcrossPackChanges() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Block donor = Blocks.BUDDING_AMETHYST;
        Block thruster = Blocks.END_ROD;
        var states = thruster.getStateDefinition().getPossibleStates();
        assertEquals(6, states.size());
        var ids = new Object2IntOpenHashMap<BlockState>();
        ids.defaultReturnValue(-1);
        ids.put(donor.defaultBlockState(), 10013);
        ids.put(Blocks.STONE.defaultBlockState(), 150);
        for (var state : states) ids.put(state, 999);
        AmethystThrusterMaterial.inheritStates(ids, thruster);
        for (var state : states) assertEquals(10013, ids.getInt(state));
        ids.put(donor.defaultBlockState(), 10328);
        AmethystThrusterMaterial.inheritStates(ids, thruster);
        for (var state : states) assertEquals(10328, ids.getInt(state));
        ids.removeInt(donor.defaultBlockState());
        AmethystThrusterMaterial.inheritStates(ids, thruster);
        for (var state : states) assertFalse(ids.containsKey(state));
        assertEquals(150, ids.getInt(Blocks.STONE.defaultBlockState()));

        var layers = Map.of(donor, BlockRenderType.CUTOUT, thruster, BlockRenderType.SOLID);
        assertEquals(BlockRenderType.CUTOUT, AmethystThrusterMaterial.inheritLayer(layers, thruster).get(thruster));
        assertEquals(BlockRenderType.SOLID, layers.get(thruster));
        assertFalse(AmethystThrusterMaterial.inheritLayer(Map.of(thruster, BlockRenderType.SOLID), thruster).containsKey(thruster));
    }

    @Test
    void resolvesHeldItemFromTheEffectivePackMap() {
        var donor = new NamespacedId("minecraft", "budding_amethyst");
        var thruster = new NamespacedId("createmanaindustry", "amethyst_thruster");
        var ids = new Object2IntOpenHashMap<NamespacedId>();
        ids.defaultReturnValue(-1);
        ids.put(thruster, 999);
        ids.put(donor, 72);
        assertEquals(72, AmethystThrusterMaterial.inheritItem(ids).getInt(thruster));
        assertEquals(999, ids.getInt(thruster));
        ids.removeInt(donor);
        var result = AmethystThrusterMaterial.inheritItem(ids);
        assertFalse(result.containsKey(thruster));
        assertEquals(-1, result.getInt(thruster));
    }
}
