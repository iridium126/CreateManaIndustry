package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ShaderPackProfileTest {
    @Test void emptyInventoryResolvesNeutralProfileWithoutIris() {
        var profile=ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of()));
        assertFalse(profile.anySourcePatch());
        assertEquals(PackCapabilities.WorldPath.BASELINE,profile.capabilities().worldPath());
        assertNull(profile.xessFg());
        assertNull(profile.dlss());
        assertFalse(profile.materialInterfaceSupported());
        assertFalse(profile.tileBodies());
        assertFalse(profile.rtwWarpSource());
        assertEquals("unknown/modified",profile.receiverPack());
        assertTrue(profile.shadowTexts().isEmpty());
        assertEquals(profile.anySourcePatch(),ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of()),true,false).anySourcePatch());
    }

    @Test void bypassAndCloudOmissionKeepRetryReasons() {
        var inventory=ShaderPackInventory.of(ShaderPatchPlanTest.photon(48));
        var bypass=ShaderPackProfile.resolve(inventory,true,false);
        assertEquals("unmodified retry",bypass.coloredLight().reason());
        assertEquals("unmodified retry",bypass.rift().reason());
        assertEquals("unmodified retry",bypass.clouds().reason());
        assertFalse(bypass.anySourcePatch());
        var omitted=ShaderPackProfile.resolve(inventory,false,true);
        assertTrue(omitted.coloredLight().enabled(),omitted.coloredLight().reason());
        assertEquals("density candidate excluded after compilation failure; sky retained",omitted.clouds().reason());
    }

    @Test void sessionProfileIsTheSingleResolutionSource() {
        var inventory=ShaderPackInventory.of(ShaderPatchPlanTest.photon(48));
        var session=ShaderPackSession.candidate(inventory);
        var profile=session.profile();
        assertSame(profile,session.profile());
        assertSame(profile.coloredLight(),session.patch());
        assertSame(profile.rift(),session.rift());
        assertSame(profile.clouds(),session.clouds());
        assertSame(profile.capabilities(),session.capabilities());
        assertSame(profile.xessFg(),session.xessFgPack());
        assertSame(profile.dlss(),session.dlssPack());
        var patch=ShaderPatchPlan.prepare(inventory);
        assertEquals(patch.family(),profile.coloredLight().family());
        assertEquals(patch.edits(),profile.coloredLight().edits());
        assertEquals(PackCapabilities.detect(inventory,patch),profile.capabilities());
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
        var neutral=ShaderPackProfile.resolve(ShaderPackInventory.of(Map.of()));
        assertTrue(neutral.optionBindings().stream().allMatch(binding->binding.family()==null));
        assertTrue(neutral.optionBindings().stream().anyMatch(binding->binding.key().equals("TAA")));
    }
}
