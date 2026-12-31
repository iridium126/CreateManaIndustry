package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.particles.shaderpack.ModelShaderOptimization.Stages;
import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormMaterialInputsTest {
    private static final String V="""
            out vec4 entityColor;
            void main() {
                entityColor = vec4(0);
                entityColor = (!gone && (p2.w > 0.0f || p3.y <= 0.0f))
                    ? vec4(1.0f, 0.0f, 0.0f, 77.0f / 255.0f) : vec4(0.0f);
            }
            """;
    private static final String F="in vec4 entityColor;\nvoid main() { result = entityColor; }";
    private static Stages pair(String v,String f) {return new Stages(v,null,null,null,f);}

    @Test void preservesIndependentRedAndAlpha() {
        var optimized=StormMaterialInputs.prepare(pair(V,F),true);
        assertTrue(optimized.vertex().contains("cmi_HitRA = entityColor.ra"));
        assertTrue(optimized.fragment().contains("vec4(cmi_HitRA.x, 0.0, 0.0, cmi_HitRA.y)"));
        assertSame(optimized,StormMaterialInputs.prepare(optimized,true));
    }

    @Test void flatHitUsesOneInstanceFlagOnlyForKnownRedOverlay() {
        var original=pair(V,F);
        var optimized=StormMaterialInputs.prepare(original,true,true);
        assertTrue(optimized.vertex().contains("flat out float cmi_Hit;"));
        assertTrue(optimized.vertex().contains("cmi_Hit = entityColor.r;"));
        assertTrue(optimized.fragment().contains("flat in float cmi_Hit;"));
        assertTrue(optimized.fragment().contains("cmi_Hit * (77.0/255.0)"));
        assertFalse(optimized.fragment().contains("cmi_HitRA"));
        assertSame(optimized,StormMaterialInputs.prepare(optimized,true,true));
        assertSame(original,StormMaterialInputs.prepare(original,false,true));
        var modified=pair(V.replace("77.0f","76.0f"),F);
        assertSame(modified,StormMaterialInputs.prepare(modified,true,true));
        assertTrue(StormMaterialInputs.tileBodies("bsl"));
        assertFalse(StormMaterialInputs.tileBodies("complementary"));
        assertFalse(StormMaterialInputs.tileBodies("unknown"));
    }

    @Test void canonicalPackIdsDriveMaterialContract(){
        for(String pack:java.util.List.of("bliss","bsl","complementary","photon","sildur","solas"))
            assertTrue(StormMaterialInputs.supported(pack),pack);
        for(String pack:java.util.List.of("iteration","iteration-rp","sundial-lite","unknown"))
            assertFalse(StormMaterialInputs.supported(pack),pack);
        assertTrue(StormMaterialInputs.tileBodies("photon"));
        assertFalse(StormMaterialInputs.tileBodies("bliss"));
    }

    @Test void removesWhiteColorAndKeepsTextureCoordinatesAndHurt() {
        String vertex="varying vec4 color; varying vec2 uv; vec4 cmi_Tint;\n"
                +V.replace("entityColor = vec4(0);","const vec3 baseTint = vec3(1.0); cmi_Tint = vec4(1); color = cmi_Tint; entityColor = vec4(0);");
        String frag="varying vec4 color; varying vec2 uv;\n"+F;
        var original=StormMaterialInputs.prepare(pair(vertex,frag),true,true);
        var packed=StormMaterialInputs.neutralColor(original,"bsl");
        assertFalse(packed.vertex().contains("varying vec4 color;"));
        assertFalse(packed.fragment().contains("varying vec4 color;"));
        assertTrue(packed.fragment().contains("const vec4 color = vec4(1.0);"));
        assertTrue(packed.fragment().contains("varying vec2 uv;"));
        assertTrue(packed.fragment().contains("flat in float cmi_Hit;"));
        assertSame(original,StormMaterialInputs.neutralColor(original,"unknown"));
        var changed=StormMaterialInputs.prepare(pair(vertex.replace("vec4(1);","vec4(0.5);"),frag),true,true);
        assertSame(changed,StormMaterialInputs.neutralColor(changed,"bsl"));
    }

    @Test void materialInterfaceRecognizesTintChainStructurally() {
        var sources = new java.util.TreeMap<String,String>(java.util.Map.of(
                "program/deferred1.glsl","DrawCloudVolumetric",
                "lib/atmospherics/clouds.glsl","DrawCloudSkybox",
                "world0/gbuffers_entities.vsh","varying vec4 color; void main(){ color = gl_Color; }",
                "world0/gbuffers_entities.fsh","varying vec4 color; void main(){}"));
        var contract=MaterialRules.resolve(ShaderPackInventory.of(sources));
        assertTrue(contract.supported());
        assertTrue(contract.tileBodies());
        var drifted=new java.util.TreeMap<>(sources);
        drifted.put("world0/gbuffers_entities.fsh","void main(){}");
        var broken=MaterialRules.resolve(ShaderPackInventory.of(drifted));
        assertFalse(broken.supported());
        assertFalse(broken.tileBodies());
    }

    @Test void neutralColorFindsTintVariableFromEffectiveStagesWithoutPackId() {
        String vertex="varying vec4 color; varying vec2 uv; vec4 cmi_Tint;\n"
                +V.replace("entityColor = vec4(0);","const vec3 baseTint = vec3(1.0); cmi_Tint = vec4(1); color = cmi_Tint; entityColor = vec4(0);");
        String frag="varying vec4 color; varying vec2 uv;\n"+F;
        var original=StormMaterialInputs.prepare(pair(vertex,frag),true,true);
        assertEquals(java.util.Optional.of("color"),MaterialRules.tintVariable(original));
        var structural=StormMaterialInputs.neutralColor(original);
        assertFalse(structural.vertex().contains("varying vec4 color;"));
        assertTrue(structural.fragment().contains("const vec4 color = vec4(1.0);"));
        assertSame(original,StormMaterialInputs.neutralColor(original,"unknown"));
        var noFragmentDeclaration=StormMaterialInputs.prepare(pair(V,F.replace("in vec4 entityColor;","in vec4 entityColor; // color\n")),true,true);
        assertTrue(MaterialRules.tintVariable(pair(
                "varying vec4 color; vec4 cmi_Tint; void main(){ color = cmi_Tint; }",
                "void main(){}")).isEmpty());
        assertSame(noFragmentDeclaration,StormMaterialInputs.neutralColor(noFragmentDeclaration));
    }

    @Test void rejectsUnknownInputsAndSideStages() {
        assertFalse(StormMaterialInputs.supported("unknown"));
        var original=pair(V,F);
        assertSame(original,StormMaterialInputs.prepare(original,false));
        for(var input:java.util.List.of(pair(V.replace("1.0f, 0.0f","1.0f, 0.5f"),F),
                pair(V,F.replace("void main","vec4 extra=entityColor; void main")),
                new Stages(V,"geometry",null,null,F),new Stages(V,null,"control","eval",F))) {
            assertSame(input,StormMaterialInputs.prepare(input,true));
        }
    }
}
