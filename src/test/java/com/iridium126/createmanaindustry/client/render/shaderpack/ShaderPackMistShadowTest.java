package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.nio.file.Files;
import java.nio.file.Path;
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
}
