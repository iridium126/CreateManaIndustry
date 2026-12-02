package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.iridium126.createmanaindustry.infrastructure.config.GeodeImpactQuality;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeodeImpactLogicTest {
    @Test
    void qualityDefaultsToMedAndUsesFourReferenceNames() {
        assertEquals(GeodeImpactQuality.MED, ClientConfig.DEFAULT_STORM_GEODE_IMPACT_QUALITY);
        assertArrayEquals(new GeodeImpactQuality[]{GeodeImpactQuality.LOW, GeodeImpactQuality.MED,
                GeodeImpactQuality.HIGH, GeodeImpactQuality.ULTRA}, GeodeImpactQuality.values());
    }

    @Test
    void clockRunsFixedStepsAndCapsCatchUp() {
        var clock = new GeodeImpactClock();
        assertEquals(1, clock.advance(1.0 / 60.0));
        assertEquals(2, clock.advance(1.0 / 30.0));
        assertEquals(0, clock.advance(1.0 / 120.0));
        assertEquals(3, clock.advance(10.0));
        assertEquals(0, clock.advance(1.0 / 120.0));
        assertEquals(0, clock.advance(-1.0));
        assertEquals(0, clock.advance(Double.NaN));
    }

    @Test
    void clockAccumulatesSubStepFrames() {
        var clock = new GeodeImpactClock();
        int steps = 0;
        for (int i = 0; i < 6; i++) steps += clock.advance(1.0 / 360.0);
        assertEquals(1, steps);
    }

    @Test
    void slotsEvictTheOldestAtCapacity() {
        var slots = new GeodeImpactSlots();
        assertEquals(-1, slots.admit(1));
        assertEquals(-1, slots.admit(2));
        assertEquals(1, slots.admit(3));
        assertEquals(2, slots.size());
        assertEquals(java.util.List.of(2L, 3L), slots.ids());
        assertTrue(slots.remove(2));
        assertEquals(-1, slots.admit(4));
        assertEquals(java.util.List.of(3L, 4L), slots.ids());
        slots.clear();
        assertEquals(0, slots.size());
    }

    @Test
    void pauseAndTickFreezeHoldTheSimulation() {
        assertTrue(GeodeImpactRuntime.frozen(true, true));
        assertTrue(GeodeImpactRuntime.frozen(false, false));
        assertTrue(GeodeImpactRuntime.frozen(true, false));
        assertFalse(GeodeImpactRuntime.frozen(false, true));
    }

    @Test
    void waterQuenchesIntoSteam() {
        assertEquals(GeodeImpactMode.STEAM, GeodeImpactMode.of(true));
        assertEquals(GeodeImpactMode.LAND, GeodeImpactMode.of(false));
    }

    @Test
    void lateEvictionKeepsTheCurrentOpacityAndFadesToZero() {
        var state = new GeodeImpactState(1, Vec3.ZERO, 20f, 1, GeodeImpactMode.LAND, null, java.util.List.of());
        state.simTime = 8.0;
        float before = state.visibility();
        state.dissipate(1.5);
        assertEquals(before, state.visibility());
        state.simTime = 9.0;
        assertTrue(state.visibility() > 0 && state.visibility() < before);
        assertEquals(0f, state.spillGain());
        state.simTime = 9.5;
        assertEquals(0f, state.visibility());
    }

    @Test
    void presetsKeepReferenceVoxelDensityAndRoundMarchSizeToWorkgroups() {
        var qualities = GeodeImpactQuality.values();
        int[][] reference = {{128, 16, 48, 512}, {192, 24, 64, 512}, {256, 32, 96, 760}, {320, 40, 128, 1016}};
        for (int i = 0; i < qualities.length; i++) {
            var preset = GeodeImpactPreset.of(qualities[i]);
            int gas = reference[i][0];
            assertEquals(gas, preset.gas());
            assertEquals(gas / 2, preset.velocity());
            assertEquals(gas / 4, preset.nearLight());
            assertEquals(gas / 8, preset.farLight());
            assertEquals(reference[i][1], preset.jacobi());
            assertEquals(reference[i][2], preset.steps());
            assertEquals(reference[i][3], preset.marchSize(1011));
            assertEquals(8, preset.marchSize(1));
        }
    }

    @Test
    void authoredBlastTargetsGrowFasterNearFullPower() {
        assertBlast(12, 3.5f, 6, 9, 5);
        assertBlast(16, 5, 9, 13, 7.5f);
        assertBlast(20, 8.5f, 16, 20, 11);
        var low = GeodeImpactLook.of(14, GeodeImpactMode.LAND);
        var high = GeodeImpactLook.of(18, GeodeImpactMode.LAND);
        assertTrue(3.5f < low.fireRadius() && low.fireRadius() < 5f);
        assertTrue(5f < high.fireRadius() && high.fireRadius() < 8.5f);
        assertTrue(high.fireRadius() - 5f > low.fireRadius() - 3.5f);
        assertEquals(GeodeImpactPreset.MAX_SPARKS, GeodeImpactLook.of(20, GeodeImpactMode.LAND).sparkCount());
    }

    private static void assertBlast(float power, float radius, float flame, float smoke, float dust) {
        var look = GeodeImpactLook.of(power, GeodeImpactMode.LAND);
        assertEquals(radius, look.fireRadius());
        assertEquals(flame, look.flameHeight());
        assertEquals(smoke, look.smokeHeight());
        assertEquals(dust, look.dustRadius());

        var steam = GeodeImpactLook.of(power, GeodeImpactMode.STEAM);
        assertEquals(radius * .9f, steam.fireRadius());
        assertEquals(smoke * .75f, steam.smokeHeight());
        assertEquals(0f, steam.flameHeight());
        assertEquals(0, steam.sparkCount());
    }

    @Test
    void collisionBoxStaysCubicAndSteamSitsOnTheWaterSurface() {
        var point = new Vec3(123.25, 67.875, -204.75);
        var dry = GeodeImpactSim.boundsAt(point, GeodeImpactMode.LAND);
        var water = GeodeImpactSim.boundsAt(point, GeodeImpactMode.STEAM);
        assertEquals(point.x - 12, dry.minX);
        assertEquals(point.z - 12, dry.minZ);
        assertEquals(point.y - 2, dry.minY);
        assertEquals(point.y, water.minY);
        for (var box : java.util.List.of(dry, water)) {
            assertEquals(24, box.getXsize());
            assertEquals(24, box.getYsize());
            assertEquals(24, box.getZsize());
        }
    }

    @Test
    void fireAndSmokeFadeMonotonicallyAndSteamNeverLightsTerrain() {
        var land = new GeodeImpactState(1, Vec3.ZERO, 16, 7, GeodeImpactMode.LAND, null, java.util.List.of());
        var water = new GeodeImpactState(2, Vec3.ZERO, 16, 7, GeodeImpactMode.STEAM, null, java.util.List.of());
        land.simTime = 2.0;
        assertEquals(1f, land.fireGain());
        land.simTime = 2.5;
        assertEquals(.5f, land.fireGain());
        land.simTime = 3.0;
        assertEquals(0f, land.fireGain());
        assertEquals(0f, water.spillGain());
        land.simTime = 7.0;
        assertEquals(1f, land.visibility());
        land.simTime = 8.5;
        assertEquals(.5f, land.visibility());
        land.simTime = 10.0;
        assertEquals(0f, land.visibility());
    }
}
