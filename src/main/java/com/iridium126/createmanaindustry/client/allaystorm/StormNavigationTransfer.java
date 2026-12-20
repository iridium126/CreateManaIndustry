package com.iridium126.createmanaindustry.client.allaystorm;

import static com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers.*;

/** Only generated IDs can own paths. Queue indices and task slots are global. */
final class StormNavigationTransfer {
    interface Range { void apply(int start, int words); }
    private final int[] sizes = new int[2];

    void stage(int write, boolean committed, boolean active, boolean rejected,
               int members, Range copy, Range clear) {
        if (!active) {
            if (rejected) copy.apply(DOME_FLOW_STATE, DEPEN_MASK - DOME_FLOW_STATE);
            return;
        }
        int count = Math.clamp(members, 0, ROSTER);
        int previous = committed ? sizes[1 - write] : 0;
        sizes[write] = count;
        if (!committed) {
            clear.apply(DOME_FLOW_STATE, DEPEN_MASK - DOME_FLOW_STATE);
            return;
        }
        if (previous == ROSTER && count == ROSTER) {
            copy.apply(DOME_FLOW_STATE, DEPEN_MASK - DOME_FLOW_STATE);
        } else {
            int shared = Math.min(previous, count);
            copy.apply(DOME_FLOW_STATE, DOME_FLOW_WORDS + shared * DOME_PATH_RECORD_WORDS);
            copy.apply(DOME_PATH_REQUESTS, NAV_EXTRA - DOME_PATH_REQUESTS + shared * NAV_EXTRA_WORDS);
            // Never expose a stale tail from an aborted candidate when population grows.
            if (count > shared) {
                clear.apply(DOME_PATH_BASE + shared * DOME_PATH_RECORD_WORDS, (count - shared) * DOME_PATH_RECORD_WORDS);
                clear.apply(NAV_EXTRA + shared * NAV_EXTRA_WORDS, (count - shared) * NAV_EXTRA_WORDS);
            }
        }
        clear.apply(DOME_PATH_CONTROL + 24, 2);
    }
}
