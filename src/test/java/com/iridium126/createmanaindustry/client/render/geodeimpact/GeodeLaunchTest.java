package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.allaystorm.StormFormationClient.FlightPose;
import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GeodeLaunchTest {
    private static final Vec3 ORIGIN = new Vec3(20_000_000, 70, -20_000_000);
    private static final StormGeodeVoxels CELLS = StormGeodeVoxels.preview();

    private static FlightPose pose(Vec3 center, Vec3 velocity) {
        return new FlightPose(center, velocity, CELLS, CELLS.pivot(.5, .5, .5), new Quaternionf(),
                new Vec3(1, 1, 1), Vec3.ZERO);
    }

    @Test void transformedBlockCentresRecoverTheOriginalPlotAtWorldBorder() {
        var voxels = new StormGeodeVoxels(20_000_000, -35, -20_000_000, 7, 4, 5, 4);
        voxels.occupy(20_000_005, -34, -19_999_997);
        Vec3 pivot = voxels.pivot(20_000_003.125, -32.25, -19_999_997.5);
        assertEquals(new Vec3(3.125, 2.75, 2.5), pivot);
        var rotation = new Quaternionf().rotationXYZ(.4f, .8f, -.5f);
        var size = new Vec3(.85, 1, 1.2);
        var flight = GeodeLaunch.tracking(UUID.randomUUID(), ORIGIN, 96, 47);
        var velocity = new Vec3(-38, 1.2, 13);
        flight.advance(.05, new FlightPose(ORIGIN, velocity, voxels, pivot, rotation, size, new Vec3(0, 2, 0)));
        assertSame(voxels, flight.voxels);
        assertEquals(2., flight.spin.length(), 1e-6);
        assertEquals(2.15, voxels.radius(pivot, size) / flight.scale, 1e-5);
        var relative = new Vector3f().set((5.5-pivot.x)*size.x, (1.5-pivot.y)*size.y, (3.5-pivot.z)*size.z);
        rotation.transform(relative);
        var world = new Vec3(relative.x, relative.y, relative.z).scale(1. / flight.scale);
        var local = new Vector3f().set(world.dot(flight.aft), world.dot(flight.up), world.dot(flight.side));
        flight.plotRotation.transform(local);
        assertEquals(5.5, pivot.x + local.x / flight.pitch.x, 1e-5);
        assertEquals(1.5, pivot.y + local.y / flight.pitch.y, 1e-5);
        assertEquals(3.5, pivot.z + local.z / flight.pitch.z, 1e-5);
        flight.stop();
        assertEquals(Vec3.ZERO, flight.spin);
        var point = ORIGIN.add(.25, -2.25, .5);
        var body = GeodeImpactBody.capture(flight, point, 96);
        assertSame(voxels, body.cells());
        assertEquals(velocity, body.velocity());
        assertEquals(new Vec3(0, 2, 0), body.omega());
        assertEquals(ORIGIN.subtract(point), body.offset());
        var recovered = body.worldToPlot().transform(new Vector3f(relative));
        assertEquals(5.5, pivot.x + recovered.x / body.pitch().x, 1e-5);
        assertEquals(1.5, pivot.y + recovered.y / body.pitch().y, 1e-5);
        assertEquals(3.5, pivot.z + recovered.z / body.pitch().z, 1e-5);
        assertNotSame(voxels, GeodeImpactBody.capture(flight, ORIGIN.add(100,0,0), 8).cells());
    }

    @Test void plotEditsReplaceOccupancyWithoutRescalingTheWake() {
        var flight = GeodeLaunch.tracking(UUID.randomUUID(), ORIGIN, 9, 53);
        var velocity = new Vec3(-38, 0, 0);
        flight.advance(.05, pose(ORIGIN, velocity));
        float scale = flight.scale;
        var next = StormGeodeVoxels.preview();
        next.occupy(-3, -3, 0);
        flight.plotDirty = true;
        flight.advance(.01, null);
        assertTrue(flight.plotDirty);
        flight.advance(.04, new FlightPose(ORIGIN, velocity, next, flight.pivot, new Quaternionf(),
                new Vec3(1, 1, 1), Vec3.ZERO));
        assertFalse(flight.plotDirty);
        assertSame(next, flight.voxels);
        assertFalse(CELLS.solid(1,1,4));
        assertTrue(next.solid(1,1,4));
        assertEquals(scale, flight.scale);
    }

    @Test void previewCrossesViewAndEndsWithAFadingWake() {
        var flight = GeodeLaunch.preview(ORIGIN, new Vec3(0, 0, -1), new Vec3(1, 0, 0), 4.5f, 1);
        flight.advance(0, null);
        assertTrue(flight.center().x < ORIGIN.x);
        assertTrue(flight.aft.x < 0);
        flight.advance(GeodeLaunch.PREVIEW_SECONDS / 2, null);
        assertEquals(ORIGIN.x, flight.center().x);
        assertTrue(flight.center().y > ORIGIN.y);
        assertEquals(1f, flight.visibility());
        flight.advance(GeodeLaunch.PREVIEW_SECONDS / 2, null);
        assertTrue(flight.center().x > ORIGIN.x);
        assertFalse(flight.emitting());
        flight.advance(GeodeLaunch.TAIL_SECONDS / 2, null);
        flight.stop();
        assertEquals(.5f, flight.visibility(), 1e-5);
        flight.advance(GeodeLaunch.TAIL_SECONDS / 2 + .001, null);
        assertTrue(flight.expired());
        assertEquals(0, flight.visibility());
    }

    @Test void strikePlacesTheBottomVoxelOnTheTargetAndPreservesApproach() {
        var shot = GeodeLaunch.strike(ORIGIN, new Vec3(1,0,0), 7, 16, 11);
        shot.advance(.25, null);
        assertTrue(shot.center().y > ORIGIN.y + 7);
        shot.advance(GeodeLaunch.PREVIEW_SECONDS - .25, null);
        assertFalse(shot.emitting());
        var body = GeodeImpactBody.capture(shot, ORIGIN, 12);
        assertEquals(7, body.radius(), 1e-5);
        assertEquals(7, body.offset().y, 1e-5);
        assertTrue(body.velocity().x > 0 && body.velocity().y < 0);
        var local = body.worldToPlot().transform(new Vector3f(0,1,0));
        assertEquals(1, local.y, 1e-5);
        assertEquals(12, GeodeImpactBody.capture(null, ORIGIN, 12).radius());
    }

    @Test void bodyFrameFollowsVelocityThroughVerticalAndBoundsEveryCorner() {
        var flight = GeodeLaunch.tracking(UUID.randomUUID(), ORIGIN, 4.5f, 7);
        Vec3 last = null;
        for (double x : new double[]{3, 1, 0, -1, -3}) {
            flight.advance(.05, pose(ORIGIN, new Vec3(x, 40, 0)));
            assertEquals(1, flight.aft.length(), 1e-7);
            assertEquals(1, flight.up.length(), 1e-7);
            assertEquals(1, flight.side.length(), 1e-7);
            assertEquals(0, flight.aft.dot(flight.up), 1e-7);
            assertTrue(flight.aft.y < -.98);
            if (last != null) assertTrue(last.dot(flight.up) > .98);
            last = flight.up;
            for (int i = 0; i < 8; i++) {
                Vec3 corner = ORIGIN.add(flight.aft.scale((i % 2 == 0 ? -4 : 20) * flight.scale))
                        .add(flight.up.scale(((i & 2) == 0 ? -6 : 6) * flight.scale))
                        .add(flight.side.scale(((i & 4) == 0 ? -6 : 6) * flight.scale));
                assertTrue(flight.bounds.inflate(1e-6).contains(corner));
            }
        }
    }

    @Test void toleratesLatePoseButRejectsJumpsAndStaleBodies() {
        var flight = GeodeLaunch.tracking(UUID.randomUUID(), ORIGIN, 4.5f, 9);
        flight.advance(.25, null);
        assertNull(flight.bounds);
        var pose = pose(ORIGIN, new Vec3(42, 0, 0));
        flight.advance(.05, pose);
        assertNotNull(flight.bounds);
        flight.advance(.1, null);
        assertTrue(flight.emitting());
        flight.advance(.05, pose(ORIGIN.add(100,0,0), pose.velocity()));
        assertFalse(flight.emitting());
        assertEquals(ORIGIN, flight.center());
        var missing = GeodeLaunch.tracking(UUID.randomUUID(), ORIGIN, 4.5f, 10);
        missing.advance(1.1, null);
        assertTrue(missing.expired());
        var longShot = GeodeLaunch.tracking(UUID.randomUUID(), ORIGIN, 4.5f, 11);
        longShot.advance(3, pose);
        assertTrue(longShot.emitting());
        longShot.advance(12, pose);
        assertFalse(longShot.emitting());
    }
}
