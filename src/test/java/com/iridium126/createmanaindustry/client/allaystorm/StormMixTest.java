package com.iridium126.createmanaindustry.client.allaystorm;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormMixTest {
    @Test void sharedTickBudgetAndEnergy() {
        var mix = new StormMix();
        assertTrue(mix.admit(30, .35f));
        assertTrue(mix.admit(30, .65f));
        for (int i = 0; i < 100; i++) assertFalse(mix.admit(30, 1));
        // Even a merged impact can lift the choir. Multiple frames cannot add voices.
        float level = mix.advance();
        assertEquals(.978f, level, 1e-6f);
        assertTrue(mix.admit(31, .35f));
        assertTrue(mix.advance() < level);
        mix.clear();
        assertEquals(0f, mix.advance());
        assertTrue(mix.admit(31, 1));
        assertTrue(mix.admit(31, 1));
    }

    @Test void smoothDistanceAndFiniteRelease() {
        assertEquals(1f, StormMix.gain(-100, 0, 144));
        assertEquals(.5f, StormMix.gain(72, 0, 144));
        assertEquals(0f, StormMix.gain(144, 0, 144));
        float level = 0;
        for (int i = 0; i < 80; i++) level = StormMix.approach(level, .68f);
        assertTrue(level > .65f && level < .68f);
        for (int i = 0; i < 180; i++) level = StormMix.approach(level, 0);
        assertEquals(0f, level);
    }

    @Test void packagedVorbisChannelsAndStreaming() throws IOException {
        String root = "/assets/createmanaindustry/";
        try (var json = getClass().getResourceAsStream(root + "sounds.json")) {
            assertNotNull(json);
            var sounds = JsonParser.parseString(new String(json.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            for (String name : new String[]{"orbit","halo","wind","tide","glint","bloom"}) {
                var spec = sounds.getAsJsonObject("storm." + name).getAsJsonArray("sounds").get(0).getAsJsonObject();
                assertEquals("createmanaindustry:storm/" + name, spec.get("name").getAsString());
                boolean stereo = name.equals("orbit") || name.equals("halo");
                assertEquals(stereo || name.equals("wind"), spec.get("stream").getAsBoolean());
                try (var ogg = getClass().getResourceAsStream(root + "sounds/storm/" + name + ".ogg")) {
                    assertNotNull(ogg);
                    byte[] header = ogg.readNBytes(40);
                    assertEquals("OggS", new String(header, 0, 4, StandardCharsets.US_ASCII));
                    assertEquals("vorbis", new String(header, 29, 6, StandardCharsets.US_ASCII));
                    assertEquals(stereo ? 2 : 1, header[39]);
                }
            }
        }
    }
}
