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
        assertEquals(XessFgPack.PHOTON,XessFgPack.detect(inventory));
        assertNull(XessFgPack.detect(ShaderPackInventory.of(Map.of("program/d4_deferred_shading.fsh","read_clouds_and_aurora()",
                "program/d1_clouds.fsh","CLOUDS_SCALE"))));
        var noTaa=ShaderPackInventory.of(Map.of(
                "program/d4_deferred_shading.fsh","read_clouds_and_aurora()",
                "program/d1_clouds.fsh","CLOUDS_SCALE"));
        assertEquals(List.of(ShaderPackFamily.PHOTON),ShaderPackFamily.detect(noTaa));
        assertNull(XessFgPack.detect(noTaa));
    }

    @Test void xessIdentityDoesNotRequireFamilyPredicatesAndDiagnosticsNameNearestFamily() {
        var xessOnly=ShaderPackInventory.of(Map.of("program/gbuffers_all_solid.vsh","clip_pos.xy += taa_offset;"));
        assertTrue(ShaderPackFamily.detect(xessOnly).isEmpty());
        assertEquals(XessFgPack.PHOTON,XessFgPack.detect(xessOnly));

        var partial=ShaderPackInventory.of(Map.of("program/d1_clouds.fsh","CLOUDS_SCALE"));
        var plan=NativeRiftPatchPlan.prepare(partial);
        assertFalse(plan.enabled());
        assertTrue(plan.reason().contains("nearest photon 1/2"),plan.reason());
        var profile=ShaderPackProfile.resolve(partial);
        assertTrue(profile.coverage().entries().stream().anyMatch(entry->entry.capability().equals("xess-fg")
                && entry.detail().contains("nearest photon 1/2")),profile.coverage().lines().toString());
        var preflight=ShaderPackPreflight.report(profile);
        assertTrue(preflight.contains("world=BASELINE"),preflight);
        assertTrue(preflight.contains("nearest photon 1/2"),preflight);
    }

    @Test void singleNativeRecipeCanSucceedDespiteAmbiguousFamilyMarkers() {
        var inventory=ShaderPackInventory.of(Map.of(
                "composite4.fsh","#include \"/programs/composite/Composite4.frag\"\nvoid main(){}\n",
                "programs/composite/Composite4.frag","""
                        void main(){
                          vec3 solidColor=vec3(0.0); vec3 worldDir=vec3(0.0); vec3 backColor=vec3(0.0);
                          solidColor.rgb=singleAtmosphereScattering(worldDir);
                          sampleClouds(worldDir);
                        }
                        """,
                "programs/composite/Composite14.frag","float DISTORTION_STRENGTH=0.0;",
                "libs/Cloud.glsl","""
                        vec4 realisticCloud(vec2 dir){ return vec4(0.0); }
                        vec4 sampleClouds(vec2 dir){ vec4 backColor=vec4(0.0); float backDepth=1.0; return backColor; }
                        vec4 planeClouds(vec2 dir){ float planeCloudHeight=100.0; float intersection=planeCloudHeight*1.0; return vec4(0.0); }
                        """,
                "program/d4_deferred_shading.fsh","read_clouds_and_aurora()",
                "program/d1_clouds.fsh","CLOUDS_SCALE"));
        assertEquals(List.of(ShaderPackFamily.PHOTON,ShaderPackFamily.SUNDIAL_LITE),
                ShaderPackFamily.detect(inventory));
        var plan=NativeRiftPatchPlan.prepare(inventory);
        assertTrue(plan.enabled(),plan.reason());
        assertEquals("sundial-lite",plan.family());
    }

    @Test void newNativeSceneFamiliesAreDetectedStructurally() {
        var makeup=ShaderPackInventory.of(Map.of(
                "common/final_fragment.glsl","blockColor = custom_sigmoid(blockColor);",
                "common/composite_vertex.glsl","exposure = clamp(luma(exposure_col), 0.0005, 100.0);"));
        assertEquals(List.of(ShaderPackFamily.MAKEUP),ShaderPackFamily.detect(makeup));
        var kappa=ShaderPackInventory.of(Map.of(
                "program/grade/grading.fsh","vec3 sceneLDR = tonemapOperator(sceneHDR);",
                "program/deferred/accumulate.fsh","#define colorHistorySampler colortex11"));
        assertEquals(List.of(ShaderPackFamily.KAPPA),ShaderPackFamily.detect(kappa));
        var vanillaPlus=ShaderPackInventory.of(Map.of(
                "program/grade/grading.fsh","vec3 sceneLDR = tonemapReinhard(sceneHDR);",
                "program/deferred/skyboxApply.fsh","layout(location = 0) out vec3 sceneColor;"));
        assertEquals(List.of(ShaderPackFamily.VANILLA_PLUS),ShaderPackFamily.detect(vanillaPlus));
        var drdestens=ShaderPackInventory.of(Map.of(
                "lib/composite/color.glsl","vec3 getAlbedo(vec2 coord) { return texture(colortex0, coord).rgb; }",
                "composite13.fsh","color = tm_reinhard_sqrt(color * EXPOSURE, .5);"));
        assertEquals(List.of(ShaderPackFamily.DRDESTENS),ShaderPackFamily.detect(drdestens));
        var sdv=ShaderPackInventory.of(Map.of(
                "main/composite14.glsl","postColOut = modifiedReinhardJodieExtended(postColOut * exposureTint);",
                "lib/lighting/shdDistort.glsl","float getDistortShape(vec2 shdPos) { return 1.0; }"));
        assertEquals(List.of(ShaderPackFamily.SUPER_DUPER_VANILLA),ShaderPackFamily.detect(sdv));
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
        var density=StormCloudDensityPatchPlan.prepare(inventory);
        assertFalse(density.enabled());
        assertTrue(density.reason().contains("ambiguous"),density.reason());
        var caps=PackCapabilities.detect(inventory,RawLayerPatchPlan.prepare(inventory));
        assertEquals(PackCapabilities.WorldPath.BASELINE,caps.worldPath());
        var receiver=com.iridium126.createmanaindustry.client.particles.shaderpack.ShadowReceiverContract.resolve(inventory);
        assertFalse(receiver.forward());
        assertTrue(receiver.reason().contains("ambiguous"),receiver.reason());
    }
}
