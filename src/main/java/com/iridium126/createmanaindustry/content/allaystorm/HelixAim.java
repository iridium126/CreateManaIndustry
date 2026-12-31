package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.world.phys.Vec3;

/** A short server-side player history. Sample once per tick, solve only on a Helix aim update. */
final class HelixAim {
    static final double HORIZON = 2.5, TIP = 24, OVERRUN = 12;
    private static final int WINDOW = 5, SIZE = 2 * WINDOW + 1;
    private final double[] x = new double[SIZE], y = new double[SIZE], z = new double[SIZE];
    private int last, count;
    private long tick = Long.MIN_VALUE;

    void observe(long now, double px, double py, double pz) {
        if (tick == now) return;
        double dx = px - x[last], dy = py - y[last], dz = pz - z[last];
        // A skipped observation or teleport must not become a new flight direction.
        if (now != tick + 1 || dx*dx + dy*dy + dz*dz > 36) count = 0;
        tick = now;
        last = (last + 1) % SIZE;
        x[last] = px;
        y[last] = py;
        z[last] = pz;
        count = Math.min(count + 1, SIZE);
    }

    private Vec3 velocity(int to) {
        int from = (to + SIZE - WINDOW) % SIZE;
        return new Vec3(x[to] - x[from], y[to] - y[from], z[to] - z[from]).scale(20.0 / WINDOW);
    }

    record Motion(Vec3 velocity, double yawRate, double limit) {
        static final Motion STILL = new Motion(Vec3.ZERO, 0, 0);

        int template(int seed, boolean airborne) {
            // One draw per wave. Never change geometry under an already installed roster.
            int threshold = airborne && velocity.lengthSqr() >= 144 ? 3 : 1;
            return (StormAttackMembers.mix(seed ^ 0x4651237) & 3) < threshold
                    ? HelixTemplate.SPEAR : HelixTemplate.VERSION;
        }

        // Integral of a constant horizontal turn and vertical velocity. The measured
        // velocity is a chord centred half a window before the current position.
        Vec3 at(Vec3 start, double seconds) {
            if (yawRate == 0) return start.add(velocity.x*seconds, velocity.y*seconds, velocity.z*seconds);
            double half = yawRate * WINDOW / 40;
            double arc = yawRate * seconds * .5;
            double scale = (WINDOW / 20.0) * Math.sin(arc) / Math.sin(half);
            double c = Math.cos(half + arc) * scale, s = Math.sin(half + arc) * scale;
            return start.add(c * velocity.x - s * velocity.z, seconds * velocity.y,
                    s * velocity.x + c * velocity.z);
        }

        Vec3 predict(Vec3 center, Vec3 target, int template, double delay) {
            if (limit == 0) return target;
            double speed = template == HelixTemplate.SPEAR ? StormMotion.HELIX_SPEAR : StormMotion.HELIX_THRUST;
            double lead = Math.clamp(delay, 0, limit);
            Vec3 initial = at(target, lead);
            if (lead == limit) return initial;
            // Aim through a populated section just behind the point, not an imaginary
            // projectile at the centre. Keep a short lead inside the forward half.
            double distance = initial.distanceTo(center);
            double depth = Math.min(TIP, Math.max(0, distance - 3));
            double best = distance - depth;
            Vec3 closest = initial;
            double prev = 0;
            // An escaping target may never be caught. A turning target may intersect
            // twice. Bracket the first crossing, or keep the closest approach.
            for (int i = 1; i <= 20; i++) {
                double t = (limit - lead) * i / 20;
                Vec3 point = at(target, lead + t);
                double gap = point.distanceTo(center) - depth - advance(speed, t);
                if (gap <= 0) {
                    for (int j = 0; j < 6; j++) {
                        double mid = (prev + t) * .5;
                        if (at(target, lead + mid).distanceTo(center) <= depth + advance(speed, mid)) t = mid;
                        else prev = mid;
                    }
                    return at(target, lead + t);
                }
                if (gap < best) {
                    best = gap;
                    closest = point;
                }
                prev = t;
            }
            return closest;
        }
    }

    Motion motion(long now) {
        if (now != tick || count <= WINDOW) return Motion.STILL;
        Vec3 v = velocity(last);
        if (v.lengthSqr() < .04) return Motion.STILL;
        if (count < SIZE) return new Motion(v, 0, HORIZON);
        Vec3 old = velocity((last + SIZE - WINDOW) % SIZE);
        double change = v.distanceToSqr(old);
        if (change < .25) return new Motion(v.add(old).scale(.5), 0, HORIZON);
        if (change > .25 * v.lengthSqr()) return new Motion(v, 0, .5);
        double turn = 0;
        if (v.horizontalDistanceSqr() > 16 && old.horizontalDistanceSqr() > 16) {
            turn = Math.atan2(old.x*v.z - old.z*v.x, old.x*v.x + old.z*v.z) * 20 / WINDOW;
            if (Math.abs(turn) < .05 || Math.abs(turn) > 1.4) turn = 0;
        }
        return new Motion(v, turn, HORIZON);
    }

    private static double advance(double speed, double t) {
        return speed * (t < .15 ? t*t/.3 : t - .075);
    }

    static double exit(Vec3 center, Vec3 axis, Vec3 target, Vec3 intercept) {
        double present = target.subtract(center).dot(axis);
        double future = intercept.subtract(center).dot(axis);
        // Preserve the original range rejection for a target already beyond the wire
        // bound. A prediction alone must never invalidate an otherwise legal attack.
        return Math.max(Math.max(-32, present), Math.min(928 - OVERRUN, future)) + OVERRUN;
    }
}
