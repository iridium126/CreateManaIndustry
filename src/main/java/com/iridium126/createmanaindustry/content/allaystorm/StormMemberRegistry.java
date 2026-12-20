package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.Arrays;
import java.util.BitSet;

/**
 * One per storm. Positive owners are globally allocated attack IDs. Outer flights
 * additionally check their cycle on arrival. A warehouse hand can also occupy a
 * sphere seat until charge/rollback, so these claims have independent lifetimes.
 */
final class StormMemberRegistry {
    static final int OUTER = -1;
    private final BitSet occupied = new BitSet();
    private final BitSet cargo = new BitSet();
    private static final int[] EMPTY = new int[0];
    private int[] owners = EMPTY;

    /** Borrowed read-only by selectors and position filters. */
    BitSet mask() { return occupied; }
    boolean get(int member) { return occupied.get(member); }

    void hold(int member) {
        cargo.set(member);
        occupied.set(member);
    }

    void drop(int member) {
        cargo.clear(member);
        if (member >= owners.length || owners[member] == 0) occupied.clear(member);
    }

    void claim(int owner, int member) {
        if (owner == 0 || occupied.get(member)) throw new IllegalStateException("Unavailable storm member " + member);
        assign(owner, member);
    }

    void seat(int owner, int member) {
        if (owner <= 0 || member < owners.length && owners[member] != 0)
            throw new IllegalStateException("Storm member already seated " + member);
        assign(owner, member);
    }

    private void assign(int owner, int member) {
        if (member >= owners.length)
            owners = Arrays.copyOf(owners, Integer.highestOneBit(Math.max(64, member)) << 1);
        owners[member] = owner;
        occupied.set(member);
    }

    void reserve(int owner, int[] members) {
        for (int member : members) claim(owner, member);
    }

    boolean release(int owner, int member) {
        if (owner == 0 || member >= owners.length || owners[member] != owner) return false;
        owners[member] = 0;
        if (!cargo.get(member)) occupied.clear(member);
        return true;
    }

    void releaseUnfinished(int owner, int[] members, BitSet finished) {
        for (int rank = 0; rank < members.length; rank++)
            if (!finished.get(rank) && !release(owner, members[rank])) finished.set(rank);
    }

    void clear() {
        occupied.clear();
        cargo.clear();
        owners = EMPTY;
    }
}
