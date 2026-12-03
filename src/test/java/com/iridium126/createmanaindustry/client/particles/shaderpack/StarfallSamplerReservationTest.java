package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.particles.engine.BurnerAllayGpu;
import com.iridium126.createmanaindustry.client.packages.render.PackageShaderCompiler;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StarfallSamplerReservationTest {
    @Test
    void mergedSamplersReserveTheAnchoredModelUnitAndNestedScopesRestore() {
        int base = ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE;
        int count = ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_COUNT;
        assertEquals(9, count);
        assertEquals(BurnerAllayGpu.TEXTURE_UNIT, base + count - 1);

        var irisUnits = Set.of(0, 1, 2);
        try (var packages = IrisSamplerReservation.open(PackageShaderCompiler.SAMPLER_BASE, 3)) {
            try (var model = IrisSamplerReservation.open(base, count)) {
                var modelUnits = IrisSamplerReservation.reserveIn(irisUnits);
                assertEquals(irisUnits.size() + count, modelUnits.size());
                assertTrue(modelUnits.contains(BurnerAllayGpu.TEXTURE_UNIT));
            }
            assertEquals(Set.of(0, 1, 2, 10, 11, 12), IrisSamplerReservation.reserveIn(irisUnits));
        }
        assertSame(irisUnits, IrisSamplerReservation.reserveIn(irisUnits));
    }
}
