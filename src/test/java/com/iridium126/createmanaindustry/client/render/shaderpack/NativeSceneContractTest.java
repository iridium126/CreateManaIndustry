package com.iridium126.createmanaindustry.client.render.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeSceneContractTest {
    static Map<String,String> layered(){return new HashMap<>(Map.of(
            "world0/composite1.fsh","#include \"/program/c1_blend_layers.fsh\"",
            "include/global.glsl","// settings",
            "program/c1_blend_layers.fsh","uniform sampler2D colortex0; void main(){fragment_color = texture(colortex0, uv).rgb; fragment_color = blend_layers_with_fog(fragment_color);}"));}
    @Test void nativeSceneIsStructuralAndRejectsChangedReaders(){
        var sources=layered();var inventory=ShaderPackInventory.of(sources);var caps=PackCapabilities.detect(inventory,RawLayerPatchPlan.prepare(inventory));
        assertEquals(PackCapabilities.WorldPath.SCENE,caps.worldPath());assertEquals(0,caps.sceneBuffer());
        var contract=caps.nativeScene();assertTrue(contract.acceptsActiveSource(sources.get(contract.readerPath())));
        assertFalse(contract.acceptsActiveSource(sources.get(contract.readerPath()).replace("sampler2D","sampler3D")));
        sources.put(contract.readerPath(),sources.get(contract.readerPath()).replace("blend_layers_with_fog","other_function"));
        assertTrue(NativeSceneContract.detect(ShaderPackInventory.of(sources)).isEmpty());
    }
    @Test void threeDimensionalNoiseDoesNotReplaceTheTwoDimensionalScene(){
        var sources=layered();sources.put("shaders.properties","texture.composite.colortex0 = clouds.dat TEXTURE_3D R8 64 64 64 RED UNSIGNED_BYTE\n");
        assertEquals(1,NativeSceneContract.detect(ShaderPackInventory.of(sources)).size());
        sources.put("shaders.properties","texture.composite.colortex0 = image.png\n");
        assertTrue(NativeSceneContract.detect(ShaderPackInventory.of(sources)).isEmpty());
    }
    @Test void conflictingFamiliesNeverSelectByRegistrationOrder(){
        var sources=layered();
        sources.put("program/composite1.glsl","vec3 color=texelFetch(colortex0,uv,0).rgb; color=pow(color,vec3(2.2));");
        sources.put("world0/composite2.fsh","#include \"/program/composite1.glsl\"\n");
        var inventory=ShaderPackInventory.of(sources);assertEquals(PackCapabilities.WorldPath.BASELINE,PackCapabilities.detect(inventory,RawLayerPatchPlan.prepare(inventory)).worldPath());
    }
    @Test void alphaBlendEncodingUsesEffectiveOption(){
        var contract=new NativeSceneContract("test","alpha",0,0,"test","","",2,true,false,WorldEffectContract.IDENTITY);
        assertEquals(2,contract.gammaForAlphaBlend(0));assertEquals(1,contract.gammaForAlphaBlend(1));
    }
    @Test void rethinkingSceneContractCarriesFamilyAndRequiresCompositeEntry(){
        var sources=Map.of(
                "world0/composite.fsh","#define COMPOSITE\n#include \"/program/composite.glsl\"\n",
                "program/composite.glsl","""
                        uniform sampler2D colortex0;
                        void main(){
                            vec3 color=texelFetch(colortex0, ivec2(0), 0).rgb;
                            color=pow(color, vec3(2.2));
                            gl_FragData[0]=vec4(color,1.0);
                        }
                        """);
        var inventory=ShaderPackInventory.of(sources);
        var contracts=NativeSceneContract.detect(inventory);
        assertEquals(1,contracts.size());
        var contract=contracts.getFirst();
        assertEquals("rethinking-forward-power",contract.id());
        assertEquals("complementary",contract.family());
        assertTrue(contract.acceptsActiveSource(sources.get("program/composite.glsl")));
        assertEquals("complementary",PackCapabilities.detect(inventory,RawLayerPatchPlan.prepare(inventory)).nativeScene().family());
    }

    @Test void compatibleSameFamilyVariantsSelectByPriorityAndKeepAlternatives(){
        var sources=Map.of(
                "world0/composite1.fsh","#include \"/program/composite1.glsl\"\n",
                "world0/composite.fsh","#define COMPOSITE\n#include \"/program/composite.glsl\"\n",
                "program/composite.glsl","""
                        uniform sampler2D colortex0;
                        void main(){
                            vec3 color=texelFetch(colortex0, ivec2(0), 0).rgb;
                            color=pow(color, vec3(2.2));
                            gl_FragData[0]=vec4(color,1.0);
                        }
                        """,
                "program/composite1.glsl","""
                        uniform sampler2D colortex0;
                        void main(){
                            vec3 color=texelFetch(colortex0, ivec2(0), 0).rgb;
                            color=pow(color, vec3(2.2));
                        }
                        """);
        var inventory=ShaderPackInventory.of(sources);
        assertEquals(2,NativeSceneContract.detect(inventory).size());
        var resolution=NativeSceneContract.resolve(inventory);
        assertNotNull(resolution.selected());
        assertEquals("rethinking-forward-power",resolution.selected().id());
        assertEquals(List.of("rethinking-forward-power","forward-power"),
                resolution.variants().stream().map(NativeSceneContract::id).toList());
        var caps=PackCapabilities.detect(inventory,RawLayerPatchPlan.prepare(inventory));
        assertEquals(PackCapabilities.WorldPath.SCENE,caps.worldPath());
        assertEquals("rethinking-forward-power",caps.nativeScene().id());
        assertEquals(2,caps.nativeSceneVariants().size());
        assertEquals(0,caps.sceneBuffer());
    }

    @Test void sameFamilyConflictingWorldContractsStayAmbiguous(){
        var first=new NativeSceneContract("test","v1",0,0,"reader","","",2.2f,false,false,WorldEffectContract.IDENTITY);
        var second=new NativeSceneContract("test","v2",1,0,"reader","","",2.2f,false,false,WorldEffectContract.IDENTITY);
        var inventory=ShaderPackInventory.of(Map.of());
        var resolution=NativeSceneContract.resolveMatches(
                List.of(new NativeSceneContract.Match(first,0),new NativeSceneContract.Match(second,0)));
        assertNull(resolution.selected());
        assertTrue(resolution.reason().contains("ambiguous native scene variants"),resolution.reason());
        assertTrue(resolution.variants().isEmpty());
    }

    @Test void emptySceneResolutionReportsUnprovenSemantics(){
        var resolution=NativeSceneContract.resolve(ShaderPackInventory.of(Map.of()));
        assertNull(resolution.selected());
        assertTrue(resolution.reason().contains("semantics unproven"),resolution.reason());
        assertTrue(resolution.variants().isEmpty());
    }

    @Test void worldEffectContractCarriesExposureAndRadianceParameters(){
        var hdr=new WorldEffectContract.Exposure(2,-1,0,0,1f,0.2f,0.125f,64f,"",0f);
        assertEquals(5f,hdr.compensationScale(),1e-6f);
        var translucent=new WorldEffectContract.Exposure(1,4,10,37,0.1f,1f,0.125f,32f,"",0f);
        assertEquals(1f,translucent.compensationScale(),1e-6f);
        var radiance=new WorldEffectContract.Radiance(0.10f,0.025f,0.035f,0.50f);
        assertEquals(0.10f,radiance.mistScale());assertEquals(0.50f,radiance.mistEmissionScale());
        var identity=WorldEffectContract.IDENTITY;
        assertEquals(1f,identity.radiance().effectScale());assertEquals(1f,identity.exposure().compensationScale());
    }
    @Test void includesWithArbitrarySuffixAndCyclesAreInventoried(@TempDir Path root)throws Exception{
        Files.writeString(root.resolve("composite.fsh"),"#include \"shaders.settings\"\n");
        Files.writeString(root.resolve("shaders.settings"),"#include \"composite.fsh\"\n#define LIGHT 1\n");
        var first=ShaderPackInventory.read(root);assertEquals(2,first.sources().size());
        Files.writeString(root.resolve("shaders.settings"),"#define LIGHT 2\n");assertNotEquals(first.digest(),ShaderPackInventory.read(root).digest());
    }
}
