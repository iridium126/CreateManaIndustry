package com.iridium126.createmanaindustry.client.xessfg;

import static org.junit.jupiter.api.Assertions.*;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import java.util.Map;
import org.junit.jupiter.api.Test;

class XessFgPackCoordinatesTest {
    @Test void photonTaauUsesItsScaleAndJitter() {
        var coordinates = XessFgPack.PHOTON.coordinates(
                options(Map.of("TAAU", true), Map.of("TAAU_RENDER_SCALE", .67f)), 7, 1920, 1080, 0, false, 2);
        assertEquals(.67f, coordinates.scaleX());
        assertEquals(.67f, coordinates.scaleY());
        assertNotEquals(0, coordinates.jitterX());
    }

    @Test void activeWarpComesFromThePackOptionsAndWeather() {
        var defaults = options(Map.of(), Map.of());
        assertEquals(XessFgCoordinates.Warp.BSL_WATER,
                XessFgPack.BSL.coordinates(defaults, 3, 1920, 1080, 1, false, 2).warp());
        assertEquals(XessFgCoordinates.Warp.SUNDIAL_LENS,
                XessFgPack.SUNDIAL.coordinates(options(Map.of(), Map.of("DISTORTION_STRENGTH", -.75f)),
                        3, 1920, 1080, 0, false, 2).warp());
        assertEquals(XessFgCoordinates.Warp.SILDUR_RAIN,
                XessFgPack.SILDUR.coordinates(defaults, 3, 1920, 1080, 0, true, 2).warp());
    }

    @Test void iterationRpRejectsExternalUpscalingAndUsesPixelRoundedFsrDimensions() {
        assertNull(XessFgPack.ITERATION_RP.coordinates(options(Map.of(), Map.of("SR_ENABLE", 1f)),
                7, 1920, 1080, 0, false, 2));
        assertNull(XessFgPack.ITERATION_RP.coordinates(options(Map.of(), Map.of("FSR2_SCALE", 5f)),
                7, 1920, 1080, 0, false, 2));
        var coordinates = XessFgPack.ITERATION_RP.coordinates(options(Map.of(), Map.of("FSR2_SCALE", 1f)),
                7, 1920, 1080, 0, false, 2);
        assertEquals(1280f / 1920, coordinates.scaleX());
        assertEquals(720f / 1080, coordinates.scaleY());
    }

    @Test void contractDataPreservesPerPackCoordinatesAndRuntimeRules() {
        var defaults = options(Map.of(), Map.of());
        assertNull(XessFgPack.BLISS.coordinates(options(Map.of("SCREENSHOT_MODE", true), Map.of()),
                0, 1920, 1080, 0, false, 0));
        assertEquals(.75f, XessFgPack.BLISS.coordinates(options(Map.of("TAA_UPSCALING", true), Map.of()),
                0, 1920, 1080, 0, false, 0).scaleX());
        var bslAlternate = XessFgPack.BSL.coordinates(options(Map.of(), Map.of("TAA_MODE", 1f)),
                1, 1920, 1080, 0, false, 0);
        assertEquals(0f, bslAlternate.jitterX());
        assertEquals(.5f, bslAlternate.jitterY());
        var complementary = XessFgPack.COMPLEMENTARY.coordinates(
                options(Map.of(), Map.of("TAA_JITTER", 0f)), 0, 1920, 1080, 0, false, 0);
        assertEquals(0f, complementary.jitterX());
        var iteration = XessFgPack.ITERATION.coordinates(defaults, 1, 1920, 1080, 0, false, 0);
        assertEquals(.50976f * .5f, iteration.jitterX(), 1e-5f);
        assertNull(XessFgPack.SUNDIAL.coordinates(options(Map.of("SR_ENABLE", true), Map.of()),
                0, 1920, 1080, 0, false, 0));
        assertEquals(XessFgCoordinates.Warp.SILDUR_REFRACTION,
                XessFgPack.SILDUR.coordinates(defaults, 0, 1920, 1080, 1, false, 0).warp());
        assertEquals(XessFgCoordinates.Warp.COMPLEMENTARY_WATER,
                XessFgPack.COMPLEMENTARY.coordinates(defaults, 0, 1920, 1080, 1, false, 0).warp());
        assertTrue(XessFgPack.COMPLEMENTARY.contract().zeroJitter().active(defaults));
        assertTrue(XessFgPack.BSL.contract().zeroJitter().active(options(Map.of("TAA_SELECTIVE", true), Map.of())));
        assertFalse(XessFgPack.BSL.contract().zeroJitter().active(defaults));
        assertEquals(.75f, XessFgPack.BLISS.contract().dlss().rasterScale(
                options(Map.of("TAA_UPSCALING", true), Map.of()), true));
        assertEquals(1f, XessFgPack.BLISS.contract().dlss().rasterScale(
                options(Map.of("TAA_UPSCALING", true), Map.of()), false));
    }

    @Test void frameGenerationRulesCoverEveryIdentityAndComposeSourceStructure() {
        assertEquals(XessFgPack.values().length, XessFgRules.identities().size());
        for (var identity : XessFgPack.values()) assertTrue(XessFgRules.identities().contains(identity), identity.name());
        var photon = XessFgRules.rules().stream().filter(rule -> rule.identity() == XessFgPack.PHOTON).findFirst().orElseThrow();
        assertTrue(photon.structure().matches(com.iridium126.createmanaindustry.client.render.shaderpack.SourceView.of(
                ShaderPackInventory.of(Map.of("program/gbuffers_all_solid.vsh", "clip_pos.xy += taa_offset;")))));
        var hand = new java.util.TreeMap<String,String>(Map.of(
                "program/gbuffers_hand.glsl", "position.y -= WorldCurvature(position.xz);"));
        assertFalse(XessFgPack.BSL.hasHandDeformation(ShaderPackInventory.of(hand)));
        hand.put("lib/vertex/worldCurvature.glsl", "float x = dot(pos, pos) / WORLD_CURVATURE_SIZE;");
        assertTrue(XessFgPack.BSL.hasHandDeformation(ShaderPackInventory.of(hand)));
        assertTrue(XessFgPack.COMPLEMENTARY.hasHandDeformation(ShaderPackInventory.of(Map.of(
                "lib/misc/handSway.glsl",
                "gl_Position.x += sin(frameTimeCounter * 0.86); gl_Position.y += cos(frameTimeCounter * 1.5);"))));
    }

    private static XessFgPack.Options options(Map<String, Boolean> flags, Map<String, Float> numbers) {
        return new XessFgPack.Options() {
            @Override public boolean flag(String key, boolean fallback) { return flags.getOrDefault(key, fallback); }
            @Override public float number(String key, float fallback) { return numbers.getOrDefault(key, fallback); }
        };
    }
}
