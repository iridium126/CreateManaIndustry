package com.iridium126.createmanaindustry.client.render.geodeimpact;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Admission order for at most two concurrent impact volumes. */
public final class GeodeImpactSlots {
    public static final int CAPACITY = 2;
    private final ArrayDeque<Long> order = new ArrayDeque<>(CAPACITY);

    /** Registers a new effect and returns the id to fast-dissipate, or -1. */
    public long admit(long id) {
        long evict = -1;
        if (order.size() >= CAPACITY) evict = order.removeFirst();
        order.addLast(id);
        return evict;
    }

    public boolean remove(long id) {
        return order.remove(id);
    }

    public int size() {
        return order.size();
    }

    public List<Long> ids() {
        return new ArrayList<>(order);
    }

    public void clear() {
        order.clear();
    }
}
