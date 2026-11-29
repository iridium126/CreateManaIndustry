package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.world.phys.Vec3;

/** Pure reference motion for the rigid-body controller and projectile solver. */
final class StormGeodeMotion {
    private StormGeodeMotion() {}

    record Orbit(double radius, double inclination, double node, double phase, double sign) {
        Vec3 offset(double elapsed) {
            double theta = phase + sign * elapsed * Math.min(.24, 8 / radius);
            double u = Math.cos(theta) * radius;
            double v = Math.sin(theta) * radius;
            return new Vec3(u * Math.cos(node) - v * Math.cos(inclination) * Math.sin(node),
                    v * Math.sin(inclination), u * Math.sin(node) + v * Math.cos(inclination) * Math.cos(node));
        }
    }

    record Shot(Vec3 velocity, Vec3 acceleration, double drag, double step, int steps) {
        Vec3 displacementAt(int end) {
            double elapsed = end * step;
            if (drag < 1e-8) return velocity.scale(elapsed).add(acceleration.scale(step * elapsed * (end + 1) / 2));
            double gain = velocityInfluence(drag, step, end);
            return velocity.scale(gain).add(acceleration.scale((elapsed - gain) / drag));
        }

        Vec3 finalVelocity() {
            if (drag < 1e-8) return velocity.add(acceleration.scale(steps * step));
            double logDamping = -steps * Math.log1p(drag * step);
            return velocity.scale(Math.exp(logDamping)).add(acceleration.scale(-Math.expm1(logDamping) / drag));
        }
    }

    static Shot solve(Vec3 from, Vec3 to, Vec3 gravity, double drag, double step,
                      double seconds, double maxSpeed) {
        if (!(step > 0) || !(seconds > 0) || drag < 0) return null;
        int steps = Math.max(1, (int) Math.round(seconds / step));
        var gravityOnly = new Shot(Vec3.ZERO, gravity, drag, step, steps);
        Vec3 gravityOffset = gravityOnly.displacementAt(steps);
        double influence = velocityInfluence(drag, step, steps);
        Vec3 velocity = to.subtract(from).subtract(gravityOffset).scale(1 / influence);
        if (!Double.isFinite(velocity.lengthSqr()) || velocity.lengthSqr() > maxSpeed * maxSpeed) return null;
        var shot = new Shot(velocity, gravity, drag, step, steps);
        return shot.finalVelocity().y < 0 ? shot : null;
    }

    private static double velocityInfluence(double drag, double step, int steps) {
        return drag < 1e-8 ? steps * step : -Math.expm1(-steps * Math.log1p(drag * step)) / drag;
    }

    static Vec3 cap(Vec3 v, double max) {
        double length = v.length();
        return length > max ? v.scale(max / length) : v;
    }
}

