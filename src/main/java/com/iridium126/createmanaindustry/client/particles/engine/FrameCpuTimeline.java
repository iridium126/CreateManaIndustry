package com.iridium126.createmanaindustry.client.particles.engine;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Locale;

/** Exclusive render-thread wall times. Only the capture window owns storage and reads clocks. */
public final class FrameCpuTimeline {
    public enum Phase {
        MAINTENANCE, CAPTURE_BEGIN, PRE_TASKS, TASKS, TICK_LOOP, TICK, SOUND_AND_SETUP,
        INPUT_AND_HOOKS, GAME_PRE, WORLD, GAME_POST, POST_HOOKS, BLIT,
        CAPTURE_END, DISPLAY, POST_DISPLAY, LIMITER, TAIL, BETWEEN
    }

    private static final Phase[] PHASES = Phase.values();
    private static final int STRIDE = PHASES.length + 2;
    private static final int BLOCK = 256;
    private final ArrayList<long[]> blocks = new ArrayList<>();
    private long[] data;
    private int base, worldDepth;
    private long head, last;
    private Phase phase, beforeWorld;

    void begin(int index, long start, long maintenanceEnd) {
        if (index / BLOCK == blocks.size()) blocks.add(new long[BLOCK * STRIDE]);
        data = blocks.get(index / BLOCK);
        base = index % BLOCK * STRIDE;
        head = last = start;
        worldDepth = 0;
        phase = Phase.MAINTENANCE;
        mark(Phase.CAPTURE_BEGIN, maintenanceEnd);
    }

    void mark(Phase next, long now) {
        data[base + phase.ordinal()] += now - last;
        last = now;
        phase = next;
        if (next == Phase.TICK) data[base + PHASES.length]++;
    }

    void world(boolean entering, long now) {
        if (entering) {
            if (worldDepth++ == 0) {
                beforeWorld = phase;
                mark(Phase.WORLD, now);
            }
        } else if (worldDepth > 0 && --worldDepth == 0) {
            mark(beforeWorld == Phase.GAME_PRE ? Phase.GAME_POST : beforeWorld, now);
        }
    }

    // The first draining head completes the final measured row.
    void nextHead(long now) {
        if (phase != Phase.BETWEEN) return;
        mark(Phase.MAINTENANCE, now);
        data[base + PHASES.length + 1] = now - head;
    }

    void write(Writer out, long[] frames, long[] scenes, int count) throws IOException {
        out.write("frame,scene_frame,tick_count,next_interval_ns");
        for (var p : PHASES) out.write("," + p.name().toLowerCase(Locale.ROOT) + "_ns");
        out.write("\n");
        for (int i = 0; i < count; i++) {
            var row = blocks.get(i / BLOCK);
            int offset = i % BLOCK * STRIDE;
            long interval = row[offset + PHASES.length + 1];
            out.write(frames[i] + "," + scenes[i] + "," + row[offset + PHASES.length] + ","
                    + (interval == 0 ? "NaN" : Long.toString(interval)));
            for (var p : PHASES) {
                out.write(interval == 0 && p == Phase.BETWEEN ? ",NaN" : "," + row[offset + p.ordinal()]);
            }
            out.write("\n");
        }
    }
}
