package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelShadowFrameTest {
    @Test void castingIsBooleanAndEnabledByDefault(){
        assertEquals(true,ClientConfig.SPEC.getValues().<net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<?>>get("allayStorm.shaderPackShadowCasting").getDefault());
        assertNull(ClientConfig.SPEC.getValues().get("allayStorm.shaderPackShadowQuality"));
        assertEquals(com.iridium126.createmanaindustry.infrastructure.config.StormSimulationBackend.AUTO,
                ClientConfig.SPEC.getValues().<net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<?>>get("allayStorm.simulationBackend").getDefault());
        assertNull(ClientConfig.SPEC.getValues().get("particles.rtCameraOcclusion"));
        assertEquals(true,ClientConfig.SPEC.getValues().<net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<?>>get("particles.receiveShadows").getDefault());
    }
    @Test void movedKeysHaveNoLegacyAliases(){
        for(String key:new String[]{"partitionMaxParticles","sameFateMaxParticles"}){
            assertNotNull(ClientConfig.SPEC.getValues().<net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<?>>get("particles."+key));
            assertNull(ClientConfig.SPEC.getValues().get("greatTricks."+key));
        }
        assertNotNull(ClientConfig.SPEC.getValues().<net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<?>>get("rendering.lod"));
        assertNull(ClientConfig.SPEC.getValues().get("allvr.lod"));
        assertNotNull(ClientConfig.SPEC.getValues().<net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<?>>get("hexcasting.hexPatternGpuBudgetMiB"));
        assertEquals(false, ClientConfig.SPEC.getValues().<net.neoforged.neoforge.common.ModConfigSpec.ConfigValue<?>>get("experimental.clientPackages").getDefault());
        assertNull(ClientConfig.SPEC.getValues().get("experimental.gpuPackages.enabled"));
        assertNull(ClientConfig.SPEC.getValues().get("packages.packageGpuAuthority"));
        assertNull(ClientConfig.SPEC.getValues().get("particles.packageGpuAuthority"));
    }
    @Test void castingReloadDoesNotSplitAFrame(){
        var before=ClientConfig.modelShadowCasting;
        try{
            ClientConfig.modelShadowCasting=true;ModelShadowFrame.begin();
            ClientConfig.modelShadowCasting=false;
            assertTrue(ModelShadowFrame.casting());
            assertTrue(ModelShadowFrame.begin());assertFalse(ModelShadowFrame.casting());
            assertFalse(ModelShadowFrame.begin());
        }finally{ClientConfig.modelShadowCasting=before;ModelShadowFrame.begin();}
    }
}
