package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.hex.pattern.HexGpuBackend;
import com.iridium126.createmanaindustry.client.packages.render.PackageShaderCompiler;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PackageSamplerReservationTest {
    private static final Set<Integer> IRIS_RESERVED = Set.of(1, 2);

    @Test
    void preservesPhotonDeferredSamplerBudgetOutsideCmiCompile() {
        assertSame(IRIS_RESERVED, IrisSamplerReservation.reserveIn(IRIS_RESERVED));
        try (var model = IrisSamplerReservation.open(ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_BASE,
                ShaderPackProgramCompiler.MERGED_SAMPLER_UNIT_COUNT)) {
            assertEquals(Set.of(1, 2, 9, 10, 11, 12, 13, 14, 15, 16, 17),
                    IrisSamplerReservation.reserveIn(IRIS_RESERVED));
        }
        assertSame(IRIS_RESERVED, IrisSamplerReservation.reserveIn(IRIS_RESERVED));
    }

    @Test
    void hexAndPackagesReserveOnlyTheirTextureBufferUnits() {
        try (var hex = IrisSamplerReservation.open(HexGpuBackend.POINT_SAMPLER_UNIT, 2)) {
            assertEquals(Set.of(1, 2, 10, 11), IrisSamplerReservation.reserveIn(IRIS_RESERVED));
            try (var packages = IrisSamplerReservation.open(PackageShaderCompiler.SAMPLER_BASE, 3)) {
                assertEquals(Set.of(1, 2, 10, 11, 12), IrisSamplerReservation.reserveIn(IRIS_RESERVED));
            }
            assertEquals(Set.of(1, 2, 10, 11), IrisSamplerReservation.reserveIn(IRIS_RESERVED));
        }
        assertSame(IRIS_RESERVED, IrisSamplerReservation.reserveIn(IRIS_RESERVED));
    }

    @Test
    void compileFailureReleasesReservationAndRestoresOverlappingScope() {
        try (var outer = IrisSamplerReservation.open(10, 3)) {
            assertThrows(IllegalStateException.class, () -> {
                try (var inner = IrisSamplerReservation.open(12, 2)) {
                    assertEquals(Set.of(1, 2, 10, 11, 12, 13), IrisSamplerReservation.reserveIn(IRIS_RESERVED));
                    throw new IllegalStateException("shader failed");
                }
            });
            assertEquals(Set.of(1, 2, 10, 11, 12), IrisSamplerReservation.reserveIn(IRIS_RESERVED));
        }
        assertSame(IRIS_RESERVED, IrisSamplerReservation.reserveIn(IRIS_RESERVED));
    }

    @Test
    void nativeCompileOnAnotherThreadDoesNotInheritReservation() throws InterruptedException {
        try (var reserved = IrisSamplerReservation.open(10, 3)) {
            var result = new AtomicReference<Set<Integer>>();
            Thread worker = new Thread(() -> result.set(IrisSamplerReservation.reserveIn(IRIS_RESERVED)));
            worker.start();
            worker.join();
            assertSame(IRIS_RESERVED, result.get());
        }
    }
}
