package com.iridium126.createmanaindustry.client.xessfg;

import static org.junit.jupiter.api.Assertions.*;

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

    private static XessFgPack.Options options(Map<String, Boolean> flags, Map<String, Float> numbers) {
        return new XessFgPack.Options() {
            @Override public boolean flag(String key, boolean fallback) { return flags.getOrDefault(key, fallback); }
            @Override public float number(String key, float fallback) { return numbers.getOrDefault(key, fallback); }
        };
    }
}
