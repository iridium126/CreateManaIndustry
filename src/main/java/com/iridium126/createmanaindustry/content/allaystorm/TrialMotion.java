package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;

/** Controls only the one real Sable body. The last stage has no yaw target or yaw damping. */
final class TrialMotion {
    static final int FLIP_TICKS = 200;
    private final double axis;
    private long flip;
    private Vec3 previous, reference = Vec3.ZERO;
    private double lastX, lastZ, remainderX, remainderZ;

    TrialMotion(double axis, long flip) { this.axis = axis; this.flip = flip; }

    static Vec3 goal(Vec3 core) { return core.add(0, 64, 0); }

    void follow(StormSableBodies.Body body, Vec3 core, long now) {
        if (previous != null) reference = StormGeodeMotion.cap(core.subtract(previous).scale(20), 16);
        previous = core;
        if (flip < 0 && body.position().distanceToSqr(goal(core)) <= 4) {
            flip = now;
            body.data().putLong("Flip", now);
        }
    }

    void apply(StormSableBodies.Step step, Vec3 core, Vec3 shaft, double rim, boolean lift, long now) {
        var body = step.body;
        Vec3 at = body.position();
        Vec3 goal = lift ? new Vec3(shaft.x, rim + 5 + at.y - body.bounds().minY, shaft.z) : goal(core);
        var velocity = StormGeodeMotion.cap(goal.subtract(at).scale(1.25).add(lift ? Vec3.ZERO : reference), lift ? 7 : 18);
        var current = body.velocity();
        // At large world coordinates a full Rapier substep may round to zero in f32.
        // Integrate only the lost part of measured velocity, never the target error.
        if (!lift && (Math.abs(at.x) >= 262144 || Math.abs(at.z) >= 262144)) {
            remainderX = remainder(at.x, lastX, remainderX, current.x * step.dt);
            remainderZ = remainder(at.z, lastZ, remainderZ, current.z * step.dt);
            double dx = (float) (at.x + remainderX) - at.x;
            double dz = (float) (at.z + remainderZ) - at.z;
            if (dx != 0 || dz != 0) {
                step.rounding(dx, dz);
                remainderX -= dx;
                remainderZ -= dz;
            }
            lastX = at.x + dx;
            lastZ = at.z + dz;
        }
        var correction = StormGeodeMotion.cap(velocity.subtract(current).scale(3.8), 28);
        step.impulse(correction.subtract(step.gravity).scale(step.dt));
        double time = flip < 0 ? 0 : (now - flip) / (double) FLIP_TICKS;
        step.turn(turn(body.orientation(), body.angularVelocity(), axis, time));
    }

    private static double remainder(double at, double last, double error, double displacement) {
        return at == last && Math.abs(displacement) < 2 * Math.ulp((float) at) ? error + displacement : 0;
    }

    static Vec3 turn(Quaterniondc orientation, Vec3 velocity, double axis, double time) {
        Vec3 error;
        double x = Math.cos(axis), z = Math.sin(axis);
        if (time >= 1) {
            var up = orientation.transform(new Vector3d(0, 1, 0));
            double sin = Math.hypot(up.x, up.z);
            double angle = Math.atan2(sin, -up.y);
            error = sin < 1e-7 ? new Vec3(x * angle, 0, z * angle)
                    : new Vec3(up.z, 0, -up.x).scale(angle / sin);
            velocity = new Vec3(velocity.x, 0, velocity.z);
        } else {
            double angle = Math.PI * time * time * (3 - 2 * time);
            var q = new Quaterniond().rotationAxis(angle, x, 0, z).mul(new Quaterniond(orientation).conjugate());
            error = new Vec3(q.x, q.y, q.z).scale(q.w < 0 ? -2 : 2);
        }
        return StormGeodeMotion.cap(error.scale(12).subtract(velocity.scale(6)), 1.2);
    }
}
