package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ShadowReceiverContract;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderPackProfileTest {
    @Test void emptyInventoryResolvesNeutralProfileWithoutIris() {
        var profile=ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of()));
        assertFalse(profile.anySourcePatch());
        assertFalse(profile.rawLayers().enabled());
        assertEquals(PackCapabilities.WorldPath.BASELINE,profile.capabilities().worldPath());
        assertNull(profile.xessFg());
        assertNull(profile.dlss());
        assertFalse(profile.materialInterfaceSupported());
        assertFalse(profile.tileBodies());
        assertFalse(profile.rtwWarpSource());
        assertEquals(ShadowReceiverContract.UNKNOWN,profile.receiverPack());
        assertTrue(profile.shadowTexts().isEmpty());
        assertEquals(profile.anySourcePatch(),ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of()),true,false).anySourcePatch());
        assertFalse(profile.coverage().entries().stream()
                .anyMatch(entry->!entry.capability().equals("options")&&entry.covered()));
        assertTrue(profile.coverage().entries().stream().anyMatch(entry->entry.capability().equals("options")&&entry.covered()));
        assertTrue(profile.coverage().entries().stream().anyMatch(entry->entry.capability().equals("native-rift")
                && !entry.covered() && !entry.detail().isEmpty()));
    }

    @Test void optionsResolveFromIndependentFamilyDetectionWhenRiftRecipeIsMissing() {
        var inventory=ShaderPackInventory.of(Map.of(
                "program/deferred1.glsl","DrawCloudVolumetric",
                "lib/atmospherics/clouds.glsl","DrawCloudSkybox"));
        var profile=ShaderPackProfile.resolve(inventory);
        assertEquals(java.util.List.of(ShaderPackFamily.BSL),profile.families());
        assertFalse(profile.rift().enabled());
        assertTrue(profile.optionBindings().stream().anyMatch(binding->binding.key().equals("ALPHA_BLEND")));
        assertTrue(profile.coverage().entries().stream().anyMatch(entry->entry.capability().equals("native-rift")
                && entry.detail().contains("deferred1.glsl")));
    }

    @Test void dlssRecipeCanProvideSuperResolutionIdentityWithoutFamilyMarkers() {
        var inventory=ShaderPackInventory.of(Map.of(
                "dimensions/composite5.fsh","void main(){ vec4 color = computeTAA(texcoord, hand); }",
                "dimensions/composite5.vsh","void main(){ gl_Position.xy = (gl_Position.xy*0.5+0.5)*RENDER_SCALE*2.0-1.0; }"));
        assertTrue(ShaderPackFamily.detect(inventory).isEmpty());
        assertNull(XessFgPack.detect(inventory));
        var result=DlssPack.inspect(inventory,null);
        assertNotNull(result.pack());
        assertEquals(XessFgPack.BLISS,result.family());
        var profile=ShaderPackProfile.resolve(inventory);
        assertEquals(XessFgPack.BLISS,profile.xessFg());
        assertNotNull(profile.dlss());
        assertTrue(profile.coverage().entries().stream().anyMatch(entry->entry.capability().equals("dlss")&&entry.covered()));
    }

    @Test void bypassAndCloudOmissionKeepRetryReasons() {
        var inventory=ShaderPackInventory.of(ShaderPackInventoryTest.rawLayerSources());
        var bypass=ShaderPackProfile.resolve(inventory,true,false);
        assertEquals("unmodified retry",bypass.rawLayers().reason());
        assertEquals("unmodified retry",bypass.rift().reason());
        assertEquals("unmodified retry",bypass.clouds().reason());
        assertFalse(bypass.anySourcePatch());
        var omitted=ShaderPackProfile.resolve(inventory,false,true);
        assertTrue(omitted.rawLayers().enabled(),omitted.rawLayers().reason());
        assertEquals("density candidate excluded after compilation failure; sky retained",omitted.clouds().reason());
    }

    @Test void sessionProfileIsTheSingleResolutionSource() {
        var inventory=ShaderPackInventory.of(ShaderPackInventoryTest.rawLayerSources());
        var session=ShaderPackSession.candidate(inventory);
        var profile=session.profile();
        assertSame(profile,session.profile());
        assertSame(profile.rawLayers(),session.rawLayers());
        assertSame(profile.rift(),session.rift());
        assertSame(profile.clouds(),session.clouds());
        assertSame(profile.capabilities(),session.capabilities());
        assertSame(profile.xessFg(),session.xessFgPack());
        assertSame(profile.dlss(),session.dlssPack());
        assertSame(profile.coverage(),session.profile().coverage());
        var raw=RawLayerPatchPlan.prepare(inventory);
        assertEquals(raw.reason(),profile.rawLayers().reason());
        assertEquals(raw.edits(),profile.rawLayers().edits());
        assertEquals(PackCapabilities.detect(inventory,raw),profile.capabilities());
        assertEquals(ShaderPackProfile.shadowSourceTexts(inventory),profile.shadowTexts());
    }

    @Test void shadowSourceFilterSelectsOnlyCandidateFiles() {
        var inventory=ShaderPackInventory.of(Map.of(
                "lib/common.glsl","common","lib/Shadows.glsl","shadow","settings/GlobalSettings.glsl","settings",
                "shaders.properties","props","program/terrain.fsh","terrain"));
        var texts=ShaderPackProfile.shadowSourceTexts(inventory);
        assertEquals(4,texts.size());
        assertFalse(texts.contains("terrain"));
    }

    @Test void shadowDistortionDetectionIsProfileOwned() {
        var inventory=ShaderPackInventory.of(Map.of(
                "lib/common.glsl","const float shadowMapBias = 1.0 - 25.6 / shadowDistance;"));
        var profile=ShaderPackProfile.resolve(inventory);
        assertNotNull(profile.shadowDistortion());
        assertEquals(2,profile.shadowDistortion().glslMode());
        assertSame(profile.shadowDistortion(),profile.shadowDistortion());
        assertNull(ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of())).shadowDistortion());
        var ambiguous=ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of(
                "lib/common.glsl","const float shadowMapBias = 1.0 - 25.6 / shadowDistance;",
                "lib/settings.glsl","#define SHADOW_DISTORTION 0.85")));
        assertNull(ambiguous.shadowDistortion(),"ambiguous conventions stay unresolved");
    }

    @Test void batchPreflightMarkdownShowsCoverageAndGaps() {
        var inventory=ShaderPackInventory.of(Map.of());
        var profile=ShaderPackProfile.resolve(inventory);
        var markdown=ShaderPackPreflight.batchMarkdown(java.util.List.of(
                new ShaderPackPreflight.Sample("demo.zip",inventory,profile)));
        assertTrue(markdown.contains("|demo.zip|"),markdown);
        assertTrue(markdown.contains("|BASELINE|1/10|"),markdown);
        assertTrue(markdown.contains("native-rift:"),markdown);
    }

    @Test void optionBindingsAreDeclaredAndFilteredByFamily() {
        assertEquals(PackOptionBindings.all().size(),
                PackOptionBindings.all().stream().map(PackOptionBinding::key).distinct().count());
        var alpha=PackOptionBindings.find("ALPHA_BLEND");
        assertNotNull(alpha);
        assertEquals(PackOptionBinding.Kind.NUMBER,alpha.kind());
        assertEquals(0.0,alpha.fallbackNumber());
        assertEquals(ShaderPackFamily.BSL,alpha.family());
        assertTrue(PackOptionBindings.find("TAA").fallbackBoolean());
        assertNull(PackOptionBindings.find("TAA").family());
        var bsl=PackOptionBindings.forFamily(ShaderPackFamily.BSL);
        assertTrue(bsl.contains(alpha));
        assertTrue(bsl.stream().anyMatch(binding->binding.key().equals("TAA")));
        assertFalse(bsl.stream().anyMatch(binding->binding.key().equals("EXPOSURE_VALUE")));
        var sildur=PackOptionBindings.forFamily(ShaderPackFamily.SILDUR);
        assertTrue(sildur.stream().anyMatch(binding->binding.key().equals("Nearshadowplane")));
        assertTrue(sildur.stream().anyMatch(binding->binding.key().equals("Farshadowplane")));
        assertTrue(sildur.stream().anyMatch(binding->binding.key().equals("shadowDistance")));
        var both=PackOptionBindings.forFamilies(java.util.List.of(ShaderPackFamily.BSL,ShaderPackFamily.SILDUR));
        assertTrue(both.stream().anyMatch(binding->binding.key().equals("ALPHA_BLEND")));
        assertTrue(both.stream().anyMatch(binding->binding.key().equals("Nearshadowplane")));
        var neutral=ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of()));
        assertTrue(neutral.optionBindings().stream().allMatch(binding->binding.family()==null));
        assertTrue(neutral.optionBindings().stream().anyMatch(binding->binding.key().equals("TAA")));
    }
}
