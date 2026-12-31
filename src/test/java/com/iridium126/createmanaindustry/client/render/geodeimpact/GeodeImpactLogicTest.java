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
        var state = state(20, 10, GeodeImpactMode.LAND);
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

    private static GeodeImpactState state(float power, float radius, GeodeImpactMode mode) {
        return new GeodeImpactState(1, Vec3.ZERO, GeodeImpactBody.sphere(radius),
                GeodeImpactLook.of(power, radius, mode), 7, mode, null, java.util.List.of());
    }

    @Test void geometryAndPowerIndependentlyAffectTheBlast() {
        var small = state(11.44f, 4.5f, GeodeImpactMode.LAND);
        var big = state(11.44f, 10, GeodeImpactMode.LAND);
        var hot = state(20, 10, GeodeImpactMode.LAND);
        assertEquals(4.5f, small.body.cells().visualRadius(small.body.pitch()));
        assertTrue(small.look.fireRadius() >= 9 && small.look.fireRadius() <= 11.5f);
        assertTrue(small.look.duration() >= 12 && small.look.duration() <= 14);
        assertTrue(big.look.fireRadius() > small.look.fireRadius() * 2);
        assertTrue(hot.look.fireRadius() > big.look.fireRadius());
        assertTrue(hot.look.strength() > big.look.strength());
        assertTrue(hot.look.duration() > 17 && hot.look.duration() <= 20);
        assertEquals(GeodeImpactLook.MAX_FRAGMENTS, hot.fragmentCount());
        assertTrue(small.fragmentCount() >= 10);
        for (var state : java.util.List.of(small, big, hot)) {
            assertTrue(state.look.dustRadius() < state.look.side() * .44);
            assertTrue(state.look.smokeHeight() < state.look.side() * .75);
            assertEquals(Math.max(24, state.look.dustRadius() * 2.42), state.look.side(), .01);
        }
    }

    @Test void collisionBoxTracksRealSizeAndSteamSitsOnTheWaterSurface() {
        var point = new Vec3(20000000.25, 67.875, -204.75);
        for (float radius : new float[]{2,4.5f,8,12}) {
            var look = GeodeImpactLook.of(16,radius,GeodeImpactMode.LAND);
            var dry = GeodeImpactSim.boundsAt(point, GeodeImpactMode.LAND, look);
            var water = GeodeImpactSim.boundsAt(point, GeodeImpactMode.STEAM, look);
            assertEquals(point.x - look.side() / 2, dry.minX);
            assertEquals(point.z - look.side() / 2, dry.minZ);
            assertEquals(point.y - look.belowGround(), dry.minY);
            assertTrue(point.y - dry.minY <= look.crater() * 1.05 + 1e-6);
            assertTrue(point.y - dry.minY >= look.side() / 6 - 1e-6);
            assertTrue(dry.maxY - .059 * look.side() >= point.y + look.smokeHeight() + look.side() / 24 - 1e-3);
            assertEquals(point.y, water.minY);
            for (var box : java.util.List.of(dry, water)) {
                assertEquals(look.side(), box.getXsize(), 1e-6);
                assertEquals(look.side(), box.getYsize(), 1e-6);
                assertEquals(look.side(), box.getZsize(), 1e-6);
            }
        }
    }

    @Test void lateSmokeCostsLessAndMaintainsSimulationSeconds() {
        var state = state(16, 7, GeodeImpactMode.LAND);
        var preset = GeodeImpactPreset.of(GeodeImpactQuality.MED);
        for(int i=0;i<4;i++) {
            state.simTime = new double[]{0,3.61,6,10}[i];
            state.stage = state.desiredStage();
            assertEquals(i,state.stage);
            assertEquals(new int[]{192,128,96,96}[i],preset.atStage(i).gas());
            var clock = new GeodeImpactClock();
            double dt = state.stepSeconds();
            double advanced=0;
            for(int frame=0;frame<120;frame++)advanced+=clock.advance(1./60,dt)*dt;
            assertEquals(2,advanced,.0001);
            if(i>0)assertEquals(0,state.fragmentCount());
        }
    }

    @Test void fireAndSmokeFadeMonotonicallyAndSteamNeverLightsTerrain() {
        var land = state(16, 7, GeodeImpactMode.LAND);
        var water = state(16, 7, GeodeImpactMode.STEAM);
        land.simTime = 3.25;
        assertEquals(1f, land.fireGain());
        land.simTime = 4.375;
        assertEquals(.5f, land.fireGain());
        land.simTime = 5.5;
        assertEquals(0f, land.fireGain());
        assertEquals(0f, water.spillGain());
        assertEquals(0, water.sparkCount());
        assertEquals(0, water.fragmentCount());
        land.simTime = land.fadeStart;
        assertEquals(1f, land.visibility());
        land.simTime = (land.fadeStart + land.endTime) * .5;
        assertEquals(.5f, land.visibility());
        land.simTime = land.endTime;
        assertEquals(0f, land.visibility());
    }
}
