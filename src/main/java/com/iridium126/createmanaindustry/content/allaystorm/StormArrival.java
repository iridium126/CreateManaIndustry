package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.BitSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.world.phys.Vec3;

/** Epochs use the existing frame revision, also captured by asynchronous GPU readbacks. */
final class StormArrival {
    private StormArrival() {}

    static UUID nearest(Set<UUID> observers, Vec3 goal, Function<UUID, Vec3> position) {
        UUID best = null;
        double distance = Double.POSITIVE_INFINITY;
        for (UUID id : observers) {
            Vec3 point = position.apply(id);
            if (point == null) continue;
            double d = goal.distanceToSqr(point);
            if (d < distance || d == distance && (best == null || id.compareTo(best) < 0)) {
                best = id;
                distance = d;
            }
        }
        return best;
    }

    static BitSet live(BitSet reported, BitSet reachable, int[] members, BitSet dead) {
        var result = (BitSet) reported.clone();
        result.and(reachable);
        for (int i = result.nextSetBit(0); i >= 0; i = result.nextSetBit(i + 1))
            if (members[i] < 0 || dead.get(members[i])) result.clear(i);
        return result;
    }
}
