package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderPackMistShadowTest {
    private static final String BIAS="    const float shadowMapBias = 1.0 - 25.6 / shadowDistance;";

    @Test void complementarySharedInclude() throws Exception {
        check(ShaderPackInventory.of(Map.of("lib/common.glsl",BIAS,
                "program/shadow.glsl","#include \"/lib/common.glsl\"")));
        var zip=Path.of("run/shaderpacks/ComplementaryUnbound_r5.9.3.zip");
        if (Files.isRegularFile(zip)) check(ShaderPackInventory.readPack(zip));
    }

    private static void check(ShaderPackInventory inventory) {
        var p=ShadowDistortionRegistry.resolve(inventory);
        assertEquals(2,p.glslMode());
        assertEquals(1f-25.6f/EuclideanShadowDistortion.shadowDistance(),p.bias(),1e-5f);
        assertEquals(.2f,p.depthScale());
    }

    @Test void unknownAndConflictingConventionsStayDisabled() {
        for (String text : new String[]{"// "+BIAS, "const float shadowMapBias = unknown;",
                BIAS+"\n#define SHADOW_DISTORTION 0.85"}) {
            assertEquals(PackShadowParams.NONE,ShadowDistortionRegistry.resolve(
                    ShaderPackInventory.of(Map.of("lib/common.glsl",text))));
        }
    }

    private static final String SILDUR_SETTINGS = """
            #ifdef gbuffers_shadows
                #define Shadows
                const float shadowDistance = 110.0;
                const float k = 1.801;
                #define Nearshadowplane 0.05
                #define Farshadowplane 0.8
                float a = exp(Nearshadowplane);
                float b = (exp(Farshadowplane)-a)*shadowDistance/128.0;
                float utilDistortion(vec2 worldpos){
                    return 1.0/(log(length(worldpos)*b+a)*k);
                }
            #endif
            """;
    private static final String SILDUR_SHADOW_VSH = """
            vec2 utilShadowDistortion(vec2 shadowpos) {
              float distortion = log(length(shadowpos.xy)*b+a)*k;
              return shadowpos.xy / distortion;
            }
            void main() {
                position.xy = utilShadowDistortion(position.xy);
                position.z /= 6.0;
            }
            """;

    @Test void sildurLogContractResolvesSharedModeThree() {
        var inventory=ShaderPackInventory.of(Map.of("shaders.settings",SILDUR_SETTINGS,"shadow.vsh",SILDUR_SHADOW_VSH));
        var p=ShadowDistortionRegistry.resolve(inventory);
        assertEquals(3,p.glslMode());
        assertEquals(1.801F,p.logK(),1e-4F);
        assertEquals(1.801F,p.bias(),1e-4F);
        assertEquals(1f/6f,p.depthScale(),1e-6F);
        float a=(float)Math.exp(0.05);
        assertEquals(a,p.logA(),1e-5F);
        assertEquals((float)((Math.exp(0.8)-a)*110.0/128.0),p.logB(),1e-5F);

        for (var drifted:List.of(
                Map.of("shaders.settings",SILDUR_SETTINGS.replace("float a = exp(Nearshadowplane);","float a = exp(Farshadowplane);"),"shadow.vsh",SILDUR_SHADOW_VSH),
                Map.of("shaders.settings",SILDUR_SETTINGS,"shadow.vsh",SILDUR_SHADOW_VSH.replace("position.z /= 6.0;","position.z *= 1.0;")),
                Map.of("shaders.settings",SILDUR_SETTINGS,"shadow.vsh",SILDUR_SHADOW_VSH.replace("return shadowpos.xy / distortion;","return shadowpos.xy * distortion;")))) {
            assertEquals(PackShadowParams.NONE,ShadowDistortionRegistry.resolve(ShaderPackInventory.of(drifted)));
        }
    }

    @Test void euclideanVariantParsesDepthScaleAndPlainFloatBias(){
        var inventory=ShaderPackInventory.of(Map.of(
                "shaders/shadow.glsl","float shadowMapBias = 1.0 - 25.6 / shadowDistance;\ngl_Position.z = gl_Position.z * 0.3;"));
        var p=ShadowDistortionRegistry.resolve(inventory);
        assertEquals(2,p.glslMode());
        assertEquals(0.3f,p.depthScale(),1e-6f);
    }

    @Test void iterationLinearMarginReadsScaleLiteralFromSource(){
        var inventory=ShaderPackInventory.of(Map.of(
                "Lib/Settings.glsl","#define SHADOW_MAP_BIAS 0.9",
                "shadow.vsh","float distortFactor = (1.0 - SHADOW_MAP_BIAS) + dist * SHADOW_MAP_BIAS;\ngl_Position.xy *= 0.93 / distortFactor;"));
        var p=ShadowDistortionRegistry.resolve(inventory);
        assertEquals(5,p.glslMode());
        assertEquals(0.93F,p.margin(),1e-6F);
        assertEquals(0.9F,p.bias(),1e-6F);
        assertTrue(p.depthScale()>0F);
    }

    @Test void sildurScaleLiteralsAreContractParametersNotDetectionFailures() {
        var changed=ShaderPackInventory.of(Map.of(
                "shaders.settings",SILDUR_SETTINGS.replace("shadowDistance/128.0","shadowDistance/64.0"),
                "shadow.vsh",SILDUR_SHADOW_VSH.replace("position.z /= 6.0;","position.z /= 8.0;")));
        var p=ShadowDistortionRegistry.resolve(changed);
        assertEquals(3,p.glslMode());
        assertEquals(1f/8f,p.depthScale(),1e-6F);
        float a=(float)Math.exp(0.05);
        assertEquals((float)((Math.exp(0.8)-a)*110.0/64.0),p.logB(),1e-5F);
    }

    @Test void scaledRadialWarpContractResolvesKappaAndVanillaPlusForms() throws Exception {
        var kappa=ShaderPackInventory.of(Map.of(
                "lib/light/warp.glsl","""
                        #define shadowmap_bias 0.85
                        float calculateWarp(in vec2 x) {
                            return length(x * 1.169) * shadowmap_bias + (1.0 - shadowmap_bias);
                        }
                        vec2 shadowmapWarp(vec2 coord, out float distortion) {
                            distortion = calculateWarp(coord);
                            return coord/distortion;
                        }
                        """,
                "program/shadow/vertex.vsh","void main(){ vec4 pos=vec4(0.0); pos.xy = shadowmapWarp(pos.xy, warp); pos.z *= 0.2; }"));
        var p=ShadowDistortionRegistry.resolve(kappa);
        assertEquals(7,p.glslMode());
        assertEquals(1.169f*0.85f,p.bias(),1e-5f);
        assertEquals(0.15f,p.margin(),1e-5f);
        assertEquals(0.2f,p.depthScale(),1e-5f);

        var vanillaPlus=ShaderPackInventory.of(Map.of(
                "lib/light/warp.glsl","""
                        #define shadowmapDistortionBias 0.85
                        float calculateWarp(in vec2 x) {
                            return length(x * 1.169) * shadowmapDistortionBias + (1.0 - shadowmapDistortionBias);
                        }
                        vec2 shadowmapWarp(vec2 coord) {
                            float distortion = calculateWarp(coord);
                            return coord/distortion;
                        }
                        """,
                "lib/shadowconst.glsl","#define shadowMapDepthConst 0.2",
                "program/shadow/vertex.vsh","void main(){ gl_Position.xy = shadowmapWarp(gl_Position.xy); gl_Position.z *= shadowMapDepthConst; }"));
        var v=ShadowDistortionRegistry.resolve(vanillaPlus);
        assertEquals(7,v.glslMode());
        assertEquals(1.169f*0.85f,v.bias(),1e-5f);
        assertEquals(0.15f,v.margin(),1e-5f);
        assertEquals(0.2f,v.depthScale(),1e-5f);

        for (String zip : List.of("Kappa_v5.3.zip","VanillaPlus_v3.3.zip")) {
            var path=Path.of("run/shaderpacks",zip);
            if (!Files.isRegularFile(path)) continue;
            var real=ShadowDistortionRegistry.resolve(ShaderPackInventory.readPack(path));
            assertEquals(7,real.glslMode(),zip);
            assertEquals(1.169f*0.85f,real.bias(),1e-5f,zip);
            assertEquals(0.15f,real.margin(),1e-5f,zip);
            assertEquals(0.2f,real.depthScale(),1e-5f,zip);
        }
    }

    @Test void sildurSampleMatchesZip() throws Exception {
        var zip=Path.of("run/shaderpacks/Sildur's Vibrant Shaders v2.02 Extreme.zip");
        if (!Files.isRegularFile(zip)) return;
        var p=ShadowDistortionRegistry.resolve(ShaderPackInventory.readPack(zip));
        assertEquals(3,p.glslMode());
        assertEquals(1.801F,p.logK(),1e-4F);
        assertEquals(1f/6f,p.depthScale(),1e-6F);
        float a=(float)Math.exp(0.05);
        assertEquals(a,p.logA(),1e-5F);
        assertEquals((float)((Math.exp(0.8)-a)*110.0/128.0),p.logB(),1e-5F);
    }
}
