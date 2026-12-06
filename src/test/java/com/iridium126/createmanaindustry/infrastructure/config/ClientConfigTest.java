package com.iridium126.createmanaindustry.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.junit.jupiter.api.Test;

class ClientConfigTest {
    @Test void shadowCastingAndReceivingAreIndependentBooleanOptionsEnabledByDefault() {
        assertBooleanDefault("allayStorm.shaderPackShadowCasting", true);
        assertBooleanDefault("particles.receiveShadows", true);
        assertAbsent("allayStorm.shaderPackShadowQuality", "particles.rtCameraOcclusion");
    }

    @Test void stormSimulationDefaultsToAutomaticBackendSelection() {
        var backend = ClientConfig.SPEC.getValues()
                .<ModConfigSpec.ConfigValue<?>>get("allayStorm.simulationBackend");
        assertNotNull(backend);
        assertEquals(StormSimulationBackend.AUTO, backend.getDefault());
    }

    @Test void renderingOptionsAreRegisteredInTheirOwningSectionsWithoutAliases() {
        for (String key : List.of("particles.partitionMaxParticles", "particles.sameFateMaxParticles",
                "rendering.lod", "hexcasting.hexPatternGpuBudgetMiB")) {
            assertNotNull(ClientConfig.SPEC.getValues().get(key), key);
        }
        assertAbsent("greatTricks.partitionMaxParticles", "greatTricks.sameFateMaxParticles", "allvr.lod");
    }

    @Test void experimentalPackageAuthorityIsOffByDefaultAndHasNoObsoleteAliases() {
        assertBooleanDefault("experimental.clientPackages", false);
        assertAbsent("experimental.gpuPackages.enabled", "packages.packageGpuAuthority", "particles.packageGpuAuthority");
    }

    private static void assertBooleanDefault(String key, boolean value) {
        var option = assertInstanceOf(ModConfigSpec.BooleanValue.class, ClientConfig.SPEC.getValues().get(key), key);
        assertEquals(Boolean.valueOf(value), option.getDefault(), key);
    }

    private static void assertAbsent(String... keys) {
        for (String key : keys) {
            assertNull(ClientConfig.SPEC.getValues().get(key), key);
        }
    }
}
