package com.iridium126.createmanaindustry.client.allaystorm;

import java.util.BitSet;

/** Each bank consumes changes independently, even when a prepared frame is rejected. */
final class StormRosterUpdates {
    private final BitSet[] dirty = {new BitSet(), new BitSet()};
    private final int start, limit;

    StormRosterUpdates(int start, int size) {
        this.start = start;
        limit = start + size;
        reset();
    }

    void reset() {
        for (var bank : dirty) bank.set(0, limit - start);
    }

    void set(int[] words, int index, int value) {
        if (words[index] == value) return;
        words[index] = value;
        for (var bank : dirty) bank.set(index - start);
    }

    interface Upload { void range(int first, int end); }

    boolean pending(int bank) { return !dirty[bank].isEmpty(); }

    void uploaded(int bank) { dirty[bank].clear(); }

    void flush(int bank, Upload sink) {
        var bits = dirty[bank];
        if (bits.isEmpty()) return;
        int calls = 0;
        for (int first = bits.nextSetBit(0); first >= 0;) {
            int end = bits.nextClearBit(first);
            int next = bits.nextSetBit(end);
            while (next >= 0 && next - end <= 64) {
                end = bits.nextClearBit(next);
                next = bits.nextSetBit(end);
            }
            // Bound driver calls for large, scattered attacks.
            if (++calls == 32 && next >= 0) {
                sink.range(start + first, start + bits.length());
                break;
            }
            sink.range(start + first, start + end);
            first = next;
        }
        bits.clear();
    }
}
