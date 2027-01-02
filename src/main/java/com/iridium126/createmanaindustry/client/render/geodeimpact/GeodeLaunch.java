package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.allaystorm.StormFormationClient.FlightPose;
import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels;
import java.util.UUID;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;

/**
 * Body-relative wind tunnel. +X points aft. The 24 x 12 x 12 box runs from -4 to +20
 * along this axis. The voxel lattice rotates independently inside the tunnel.
 */
final class GeodeLaunch extends GeodeVolume {
    static final double PREVIEW_SECONDS = 3.2;
    static final double TAIL_SECONDS = .65;
    private static final double FLIGHT_SECONDS = 300 / 20.0;
    private static final Vec3 UP = new Vec3(0, 1, 0);
    private static final Vec3 X = new Vec3(1, 0, 0);

    final UUID body;
    float scale;
    StormGeodeVoxels voxels;
    boolean plotDirty;
    final Matrix3f plotRotation = new Matrix3f();
    private final Matrix3f basis = new Matrix3f();
    Vec3 pivot, pitch, spin = Vec3.ZERO;
    private Vec3 blockScale;
    private final Vec3 start, path, lift;
    private Vec3 center;
    Vec3 motion = Vec3.ZERO, omega = Vec3.ZERO;
    Vec3 target;
    float strikePower;
    GeodeImpactMode strikeMode;
    AABB transferred;
    Vec3 aft, up, side;
    AABB bounds;
    float speed, turnY, turnZ;
    private double age, lost;
    private double stopped = Double.POSITIVE_INFINITY;

    private GeodeLaunch(UUID body, Vec3 start, Vec3 path, Vec3 lift, float radius, int seed) {
        super(seed);
        this.body = body;
        this.start = center = start;
        this.path = path;
        this.lift = lift;
        scale = radius * .5f;
    }

    static GeodeLaunch tracking(UUID body, Vec3 point, float radius, int seed) {
        return new GeodeLaunch(body, point, null, null, radius, seed);
    }

    static GeodeLaunch preview(Vec3 eye, Vec3 look, Vec3 right, float radius, int seed) {
        Vec3 vertical = right.cross(look).normalize();
        Vec3 path = right.scale(14 * radius).add(look.scale(-3 * radius));
        Vec3 start = eye.add(look.scale(9.5 * radius)).subtract(path.scale(.5)).add(vertical.scale(.45 * radius));
        var launch = new GeodeLaunch(null, start, path, vertical.scale(radius), radius, seed);
        launch.voxels = StormGeodeVoxels.preview();
        launch.pivot = launch.voxels.pivot(.5, .5, .5);
        launch.pitch = new Vec3(2 / 4.5, 2 / 4.5, 2 / 4.5);
        return launch;
    }

    boolean preview() { return body == null; }
    /** An arcing shot terminates with the bottom of the actual preview lattice on the target. */
    static GeodeLaunch strike(Vec3 point, Vec3 right, float radius, float power, int seed) {
        Vec3 path = right.scale(8 * radius).add(0, -6 * radius, 0);
        Vec3 lift = UP.scale(radius);
        var shot = new GeodeLaunch(null, point.add(0, 2.2 * radius, 0).subtract(path), path, lift, radius, seed);
        shot.voxels = StormGeodeVoxels.preview();
        shot.pivot = shot.voxels.pivot(.5, .5, .5);
        shot.pitch = new Vec3(2 / 4.5, 2 / 4.5, 2 / 4.5);
        shot.target = point;
        shot.strikePower = power;
        return shot;
    }

    Matrix3f basis() { return new Matrix3f(basis); }
    boolean emitting() { return age < stopped; }
    boolean expired() { return age >= stopped + TAIL_SECONDS || (!emitting() && aft == null); }
    void stop() {
        stopped = Math.min(stopped, age);
        turnY = turnZ = 0;
        spin = Vec3.ZERO;
    }

    @Override Vec3 center() { return center; }

    @Override int sparkCount() { return sim.preset.gas() * 3; }

    @Override float visibility() {
        return emitting() ? 1f : GeodeImpactClock.fade(age, stopped, stopped + TAIL_SECONDS);
    }

    /** Clocked by game time so that pausing, /tick freeze and off-screen expiry agree. */
    void advance(double seconds, FlightPose pose) {
        age += seconds;
        if (!emitting()) return;
        Vec3 velocityNow;
        if (preview()) {
            double t = Math.min(1, age / PREVIEW_SECONDS);
            center = start.add(path.scale(t)).add(lift.scale(t * (2.4 - 3.6 * t)));
            velocityNow = path.add(lift.scale(2.4 - 7.2 * t)).scale(1. / PREVIEW_SECONDS);
            if (t == 1) stop();
        } else if (age >= FLIGHT_SECONDS) {
            stop();
            return;
        } else {
            if (pose == null || !Double.isFinite(pose.center().lengthSqr()) || !Double.isFinite(pose.velocity().lengthSqr())) {
                lost += seconds;
                if (lost > (aft == null ? 1 : .25)) stop();
                return;
            }
            double maxTravel = 8 + 96 * (seconds + lost);
            if (aft != null && pose.center().distanceToSqr(center) > maxTravel * maxTravel) {
                stop();
                return;
            }
            center = pose.center();
            velocityNow = pose.velocity();
            omega = pose.angularVelocity();
            lost = 0;
            if (voxels != pose.voxels() || !pose.scale().equals(blockScale)) {
                // Fit the measured shell once. Small edits must not rescale the existing wake.
                float fit = Math.max(1, pose.voxels().radius(pose.pivot(), pose.scale()) / 2.15f);
                if (voxels == null || fit > scale * 1.25f) scale = fit;
                voxels = pose.voxels();
                blockScale = pose.scale();
                pitch = blockScale.scale(1. / scale);
            }
            plotDirty = false;
            pivot = pose.pivot();
        }
        double velocity = velocityNow.length();
        if (velocity > 1) {
            motion = velocityNow;
            Vec3 direction = motion.scale(-1 / velocity);
            double weight = aft == null ? 1 : 1 - Math.exp(-seconds * 22);
            speed += (float) ((Math.min(velocity, 80) - speed) * weight);
            // Parallel transport avoids the sudden roll of a world-up lookAt near a vertical shot.
            Vec3 previous = aft;
            aft = previous == null || previous.dot(direction) < -.8 ? direction : previous.lerp(direction, weight).normalize();
            Vec3 normal = up == null ? UP : up;
            if (Math.abs(aft.dot(normal)) > .995) normal = Math.abs(aft.y) < .9 ? UP : X;
            side = aft.cross(normal).normalize();
            up = side.cross(aft);
            if (previous != null && seconds > 0) {
                turnY = (float) Math.clamp(-previous.dot(up) / seconds, -1.4, 1.4);
                turnZ = (float) Math.clamp(-previous.dot(side) / seconds, -1.4, 1.4);
            }
        } else if (aft != null) {
            speed *= (float) Math.exp(-seconds * 6);
            if (speed < 1) stop();
        }
        if (aft != null) {
            basis.set((float) aft.x, (float) aft.y, (float) aft.z,
                    (float) up.x, (float) up.y, (float) up.z, (float) side.x, (float) side.y, (float) side.z);
            if (target != null) plotRotation.set(basis);
            if (!preview() && emitting()) {
                plotRotation.set(pose.rotation()).transpose().mul(basis);
                var omega = pose.angularVelocity();
                // The transported wind frame itself rotates by (0, -turnZ, turnY).
                spin = new Vec3(omega.dot(aft), omega.dot(up) + turnZ, omega.dot(side) - turnY);
            }
            Vec3 mid = center.add(aft.scale(8 * scale));
            double x = extent(aft.x, up.x, side.x), y = extent(aft.y, up.y, side.y), z = extent(aft.z, up.z, side.z);
            bounds = new AABB(mid.x - x, mid.y - y, mid.z - z, mid.x + x, mid.y + y, mid.z + z);
        }
    }

    private double extent(double a, double b, double c) {
        // The GPU transforms the far end (+20) in floats, including non-integral measured scales.
        return scale * (12 * Math.abs(a) + 6 * (Math.abs(b) + Math.abs(c))) + 2 * Math.ulp(20f * scale);
    }
}
