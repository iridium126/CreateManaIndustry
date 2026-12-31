package com.iridium126.createmanaindustry.client.render.geodeimpact;

/** Fixed per-stage timestep, independent of the display rate. Carries the remainder across stages. */
public final class GeodeImpactClock {
    public static final double STEP = 1.0 / 60.0;
    public static final int MAX_CATCH_UP = 3;
    private double accumulator;

    public int advance(double frameSeconds) {
        return advance(frameSeconds, STEP);
    }

    int advance(double frameSeconds, double step) {
        if (!(frameSeconds > 0.0)) return 0;
        accumulator += frameSeconds;
        int steps = (int) Math.floor(accumulator / step);
        if (steps > MAX_CATCH_UP) {
            steps = MAX_CATCH_UP;
            accumulator = 0.0;
            return steps;
        }
        if (steps > 0) accumulator -= steps * step;
        return steps;
    }

    public void reset() {
        accumulator = 0.0;
    }

    static float fade(double time, double start, double end) {
        double t = Math.max(0.0, Math.min(1.0, (time - start) / (end - start)));
        return (float) (1.0 - t * t * (3.0 - 2.0 * t));
    }
}
