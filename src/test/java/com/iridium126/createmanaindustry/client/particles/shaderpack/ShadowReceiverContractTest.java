package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackFamily;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShadowReceiverContractTest {
    @Test void unknownPackCannotAuthorizeMaterialChanges(){
        var contract=ShadowReceiverContract.resolve(ShaderPackInventory.of(Map.of("a.fsh","void main(){}")));
        assertFalse(contract.forward());assertEquals(ShadowReceiverContract.UNKNOWN,contract.pack());
        assertThrows(IllegalStateException.class,()->contract.adapt(new ModelShaderOptimization.Stages("",null,null,null,"")));
    }
    @Test void versionTolerantStructureKeepsForwardContractAndDriftFailsClosed(){
        var stock=ShaderPackInventory.of(Map.of(
                "program/deferred1.glsl","DrawCloudVolumetric",
                "lib/atmospherics/clouds.glsl","DrawCloudSkybox"));
        var contract=ShadowReceiverContract.resolve(stock);
        assertTrue(contract.forward());assertEquals("bsl",contract.pack());
        var updated=ShaderPackInventory.of(Map.of(
                "program/deferred1.glsl","DrawCloudVolumetric",
                "lib/atmospherics/clouds.glsl","DrawCloudSkybox",
                "lib/updated.glsl","// unrelated new version content"));
        assertNotEquals(stock.digest(),updated.digest());
        assertTrue(ShadowReceiverContract.resolve(updated).forward());
        var drifted=ShaderPackInventory.of(Map.of(
                "program/deferred1.glsl","OtherCloudEntry",
                "lib/atmospherics/clouds.glsl","DrawCloudSkybox"));
        var unknown=ShadowReceiverContract.resolve(drifted);
        assertFalse(unknown.forward());assertEquals(ShadowReceiverContract.UNKNOWN,unknown.pack());
        var ambiguous=ShaderPackInventory.of(Map.of(
                "program/deferred1.glsl","DrawCloudVolumetric",
                "lib/atmospherics/clouds.glsl","DrawCloudSkybox",
                "program/d4_deferred_shading.fsh","read_clouds_and_aurora()",
                "program/d1_clouds.fsh","CLOUDS_SCALE"));
        var rejected=ShadowReceiverContract.resolve(ambiguous);
        assertFalse(rejected.forward());assertEquals(ShadowReceiverContract.UNKNOWN,rejected.pack());
    }
    @Test void directForwardLightingStructureDoesNotNeedFamilyMarkers(){
        var inventory=ShaderPackInventory.of(Map.of(
                "lib/lighting/forwardLighting.glsl","void GetLighting(inout vec3 albedo){ }",
                "lib/lighting/shadows.glsl","""
                        vec3 GetShadow(vec3 worldPos){ return vec3(1.0); }
                        vec3 GetSubsurfaceShadow(vec3 worldPos){ return vec3(1.0); }
                        float GetCloudShadow(vec3 worldPos){ return 1.0; }
                        """));
        assertTrue(ShaderPackFamily.detect(inventory).isEmpty());
        var contract=ShadowReceiverContract.resolve(inventory);
        assertTrue(contract.forward());assertEquals("bsl",contract.pack());
    }

    @Test void partialForwardDeclarationsWithoutFamilyMarkersStayUnknown(){
        var partial=ShaderPackInventory.of(Map.of(
                "lib/lighting/forwardLighting.glsl","void GetLighting(inout vec3 albedo){ }"));
        var contract=ShadowReceiverContract.resolve(partial);
        assertFalse(contract.forward());
        assertEquals(ShadowReceiverContract.UNKNOWN,contract.pack());
    }

    @Test void forwardAdaptationRequiresCatalogRules(){
        var unknownForward=new ShadowReceiverContract("unknown",true,"test");
        assertThrows(IllegalArgumentException.class,()->unknownForward.adapt(
                new ModelShaderOptimization.Stages("v",null,null,null,"void main(){}")));
    }

    @Test void visibilityRewriteRetainsLightingAndDisabledShadowBranches(){
        var contract=new ShadowReceiverContract("bsl",true,"test");
        String f="vec3 SampleBasicShadow(vec3 p){return vec3(0.);}\nvec3 GetShadow(vec3 p){return SampleBasicShadow(p);}\nfloat GetCloudShadow(vec3 p){return .3;}\nvoid GetLighting(inout vec3 a){a*=GetShadow(vec3(0))*max(dot(vec3(1),vec3(1)),0.);}";
        String adapted=contract.adapt(new ModelShaderOptimization.Stages("v",null,null,null,f)).fragment();
        assertTrue(adapted.contains("GetShadow(vec3 p){ return vec3(1.0); }"));assertTrue(adapted.contains("GetCloudShadow(vec3 p){ return 1.0; }"));
        assertTrue(adapted.contains("max(dot(vec3(1),vec3(1)),0.)"));
        String disabled=f.replace("return SampleBasicShadow(p);","return vec3(p.y);");
        assertTrue(contract.adapt(new ModelShaderOptimization.Stages("v",null,null,null,disabled)).fragment().contains("return vec3(p.y);"));
        assertThrows(IllegalArgumentException.class,()->contract.adapt(new ModelShaderOptimization.Stages("",null,null,null,f.replace("return SampleBasicShadow(p);","imageStore(x,y,z);return SampleBasicShadow(p);"))));
    }
}
