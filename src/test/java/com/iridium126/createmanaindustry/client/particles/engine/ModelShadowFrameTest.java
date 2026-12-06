package com.iridium126.createmanaindustry.client.particles.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import org.junit.jupiter.api.Test;

class ModelShadowFrameTest {
    @Test void castingAndReceivingAreIndependentAndLatchedUntilTheNextFrame() {
        boolean oldCasting = ClientConfig.modelShadowCasting;
        boolean oldReceiving = ClientConfig.particleReceiveShadows;
        try {
            ClientConfig.modelShadowCasting = true;
            ClientConfig.particleReceiveShadows = true;
            ModelShadowFrame.begin();
            assertTrue(ModelShadowFrame.casting());
            assertTrue(ModelShadowFrame.receivesShadows());
            assertEquals("FULL", ModelShadowFrame.diagnosticLabel());

            ClientConfig.modelShadowCasting = false;
            assertTrue(ModelShadowFrame.casting(), "A reload must not change an in-flight frame");
            assertTrue(ModelShadowFrame.begin());
            assertFalse(ModelShadowFrame.casting());
            assertTrue(ModelShadowFrame.receivesShadows());
            assertEquals("OFF", ModelShadowFrame.diagnosticLabel());

            ClientConfig.particleReceiveShadows = false;
            assertTrue(ModelShadowFrame.receivesShadows(), "Receiving is latched too");
            assertTrue(ModelShadowFrame.begin(), "Receiving-only changes invalidate the measurement window");
            assertFalse(ModelShadowFrame.casting());
            assertFalse(ModelShadowFrame.receivesShadows());
            assertFalse(ModelShadowFrame.begin(), "An unchanged frame must not invalidate measurements");

            ClientConfig.modelShadowCasting = true;
            assertTrue(ModelShadowFrame.begin());
            assertTrue(ModelShadowFrame.casting());
            assertFalse(ModelShadowFrame.receivesShadows(), "Casting need not enable receiving");
        } finally {
            ClientConfig.modelShadowCasting = oldCasting;
            ClientConfig.particleReceiveShadows = oldReceiving;
            ModelShadowFrame.begin();
        }
    }
}
