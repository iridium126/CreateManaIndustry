package com.iridium126.createmanaindustry.client.particles.shaderpack;

import java.util.HashSet;
import java.util.Set;

/** Texture units bound by CMI during draws with the Iris program being compiled. */
public final class IrisSamplerReservation implements AutoCloseable {
    private static final ThreadLocal<Set<Integer>> ACTIVE = new ThreadLocal<>();
    private final Set<Integer> previous;
    private boolean closed;

    private IrisSamplerReservation(int firstUnit, int unitCount) {
        previous = ACTIVE.get();
        var units = previous == null ? new HashSet<Integer>() : new HashSet<>(previous);
        for (int offset = 0; offset < unitCount; offset++) {
            units.add(firstUnit + offset);
        }
        ACTIVE.set(units);
    }

    public static IrisSamplerReservation open(int firstUnit, int unitCount) {
        return new IrisSamplerReservation(firstUnit, unitCount);
    }

    public static Set<Integer> reserveIn(Set<Integer> irisUnits) {
        var cmiUnits = ACTIVE.get();
        if (cmiUnits == null) {
            return irisUnits;
        }
        var units = new HashSet<>(irisUnits);
        units.addAll(cmiUnits);
        return units;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (previous == null) {
            ACTIVE.remove();
        } else {
            ACTIVE.set(previous);
        }
    }
}
