package com.iridium126.createmanaindustry.client.particles.shaderpack;
import com.iridium126.createmanaindustry.client.particles.engine.BurnerAllayGpu;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class StarfallSamplerReservationTest {
 @Test void mergedSamplersReserveTheAnchoredModelUnitAndNestedScopesRestore(){
    int units=ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_COUNT;
    assertEquals(9,units);
    assertEquals(BurnerAllayGpu.TEXTURE_UNIT, ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE + units - 1);
    assertFalse(PackageSamplerReservation.active());
    try(var outer=PackageSamplerReservation.open()){
        assertEquals(3,PackageSamplerReservation.units());
        try(var inner=PackageSamplerReservation.open(units)){
            assertEquals(units,PackageSamplerReservation.units());
            try(var nested=PackageSamplerReservation.open(4)){
                assertEquals(units,PackageSamplerReservation.units());
            }
        }
        assertEquals(3,PackageSamplerReservation.units());
    }
    assertFalse(PackageSamplerReservation.active());
    assertThrows(IllegalArgumentException.class,()->PackageSamplerReservation.open(units+1));
 }
}
