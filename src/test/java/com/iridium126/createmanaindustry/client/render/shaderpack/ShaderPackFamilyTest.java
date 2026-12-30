package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderPackFamilyTest {
    @Test void familyTableMatchesNativeSkyAndFrameGenerationContractsIndependently() {
        var inventory=ShaderPackInventory.of(Map.of(
                "program/d4_deferred_shading.fsh","read_clouds_and_aurora()",
                "program/d1_clouds.fsh","#define CLOUDS_SCALE 1.0",
                "program/gbuffers_all_solid.vsh","clip_pos.xy += taa_offset;"));
        assertEquals(List.of(ShaderPackFamily.PHOTON),ShaderPackFamily.detect(inventory));
        assertEquals(XessFgPack.PHOTON,XessFgPack.detect(inventory,"photon"));
        assertNull(XessFgPack.detect(inventory,"bsl"));
        assertNull(XessFgPack.detect(inventory,"unknown"));
        var noTaa=ShaderPackInventory.of(Map.of(
                "program/d4_deferred_shading.fsh","read_clouds_and_aurora()",
                "program/d1_clouds.fsh","CLOUDS_SCALE"));
        assertEquals(List.of(ShaderPackFamily.PHOTON),ShaderPackFamily.detect(noTaa));
        assertNull(XessFgPack.detect(noTaa,"photon"));
    }

    @Test void ambiguousFamiliesStayDisabled() {
        var inventory=ShaderPackInventory.of(Map.of(
                "program/d4_deferred_shading.fsh","read_clouds_and_aurora()",
                "program/d1_clouds.fsh","CLOUDS_SCALE",
                "program/deferred1.glsl","DrawCloudVolumetric GetClouds",
                "lib/atmospherics/clouds.glsl","DrawCloudSkybox",
                "lib/atmospherics/clouds/mainClouds.glsl","GetClouds"));
        assertEquals(List.of(ShaderPackFamily.PHOTON,ShaderPackFamily.COMPLEMENTARY,ShaderPackFamily.BSL),
                ShaderPackFamily.detect(inventory));
        var plan=NativeRiftPatchPlan.prepare(inventory);
        assertFalse(plan.enabled());
        assertTrue(plan.reason().contains("ambiguous"),plan.reason());
    }
}
