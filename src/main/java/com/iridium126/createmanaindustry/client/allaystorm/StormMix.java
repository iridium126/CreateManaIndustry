package com.iridium126.createmanaindustry.client.allaystorm;

/** Per listener, in simulation ticks. No particle counts or frame clock required. */
final class StormMix {
    private long tick = Long.MIN_VALUE;
    private int emitted;
    private float energy;

    boolean admit(long now, float weight) {
        if (tick != now) {
            tick = now;
            emitted = 0;
        }
        energy = Math.max(energy, weight);
        if (emitted >= 2) return false;
        emitted++;
        return true;
    }

    float advance() {
        energy *= .978f;
        return energy;
    }

    void clear() {
        tick = Long.MIN_VALUE;
        emitted = 0;
        energy = 0;
    }

    static float gain(double distance, double near, double far) {
        double x = Math.clamp((far - distance) / (far - near), 0, 1);
        return (float)(x * x * (3 - 2 * x));
    }

    static float approach(float current, float target) {
        float next = current + (target - current) * (target > current ? .055f : .041f);
        return next < .001f && target == 0 ? 0 : next;
    }
}
