package com.iridium126.createmanaindustry.client.render.amethystthruster;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.PriorityQueue;
import org.joml.Vector3dc;

/** Keeps only the nearest visible nozzles and uploads them in back-to-front draw order. */
public final class AmethystPlumeBatch {
    private record Nozzle(float x, float y, float z, float axisX, float axisY, float axisZ,
                          float sideX, float sideY, float sideZ, float driftX, float driftY, float driftZ,
                          float distanceSquared, long key, float seed) {}

    private static final Comparator<Nozzle> BACK_TO_FRONT =
            Comparator.comparingDouble(Nozzle::distanceSquared).thenComparingLong(Nozzle::key).reversed();

    private final PriorityQueue<Nozzle> nearest = new PriorityQueue<>(AmethystPlumeGpu.MAX_PLUMES, BACK_TO_FRONT);
    private final ArrayList<Nozzle> sorted = new ArrayList<>(AmethystPlumeGpu.MAX_PLUMES);

    public boolean admits(float distanceSquared, long key) {
        Nozzle farthest = nearest.peek();
        return nearest.size() < AmethystPlumeGpu.MAX_PLUMES || distanceSquared < farthest.distanceSquared
                || distanceSquared == farthest.distanceSquared && key < farthest.key;
    }

    public void add(float x, float y, float z, Vector3dc axis, Vector3dc side, Vector3dc drift,
                    float distanceSquared, long key, float seed) {
        if (!admits(distanceSquared, key)) return;
        if (nearest.size() == AmethystPlumeGpu.MAX_PLUMES) nearest.remove();
        nearest.add(new Nozzle(x, y, z, (float) axis.x(), (float) axis.y(), (float) axis.z(),
                (float) side.x(), (float) side.y(), (float) side.z(),
                (float) drift.x(), (float) drift.y(), (float) drift.z(), distanceSquared, key, seed));
    }

    public int size() {
        return nearest.size();
    }

    public void clear() {
        nearest.clear();
        sorted.clear();
    }

    public FloatBuffer write(FloatBuffer target, int volumeLimit, int sparkLimit) {
        sorted.clear();
        sorted.addAll(nearest);
        sorted.sort(BACK_TO_FRONT);
        for (Nozzle n : sorted) {
            int steps;
            int sparks;
            if (n.distanceSquared <= 32 * 32) {
                steps = 32;
                sparks = sparkLimit;
            } else if (n.distanceSquared <= 64 * 64) {
                steps = 20;
                sparks = (sparkLimit + 1) / 2;
            } else {
                steps = 12;
                sparks = (sparkLimit + 3) / 4;
            }
            target.put(n.x).put(n.y).put(n.z).put(Math.min(steps, volumeLimit));
            target.put(n.axisX).put(n.axisY).put(n.axisZ).put(sparks);
            target.put(n.sideX).put(n.sideY).put(n.sideZ).put(n.seed);
            target.put(n.driftX).put(n.driftY).put(n.driftZ).put(0);
        }
        return target.flip();
    }
}
