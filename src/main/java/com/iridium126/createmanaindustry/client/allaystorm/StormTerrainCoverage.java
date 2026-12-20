package com.iridium126.createmanaindustry.client.allaystorm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Set;
import net.minecraft.world.phys.AABB;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.Section;

/** Section union of independent swept envelopes. Moving bodies still use the full broad phase. */
final class StormTerrainCoverage {
    private record Box(int x0, int y0, int z0, int x1, int y1, int z1) {
        boolean contains(int x, int y, int z) {
            return x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1;
        }
    }

    private final ArrayList<Box> previous = new ArrayList<>();
    private final HashMap<Section, Integer> counts = new HashMap<>();
    private int size, bottom, top;
    private boolean changed;
    private double x0, y0, z0, x1, y1, z1;

    void begin(int bottom, int top) {
        this.bottom = bottom;
        this.top = top;
        size = 0;
        changed = false;
        x0 = y0 = z0 = Double.POSITIVE_INFINITY;
        x1 = y1 = z1 = Double.NEGATIVE_INFINITY;
    }

    void include(double ax, double ay, double az, double bx, double by, double bz) {
        x0 = Math.min(x0, ax); y0 = Math.min(y0, ay); z0 = Math.min(z0, az);
        x1 = Math.max(x1, bx); y1 = Math.max(y1, by); z1 = Math.max(z1, bz);
        int left = section(ax), low = Math.max(bottom, section(ay)), back = section(az);
        int right = section(bx), high = Math.min(top, section(by)), front = section(bz);
        if (low > high) return;
        Box old = size < previous.size() ? previous.get(size) : null;
        int index = size++;
        if (old != null && old.x0 == left && old.y0 == low && old.z0 == back
                && old.x1 == right && old.y1 == high && old.z1 == front) return;
        Box next = new Box(left, low, back, right, high, front);
        if (old == null) previous.add(next);
        else {
            previous.set(index, next);
            adjust(old, next, -1);
        }
        adjust(next, old, 1);
    }

    private static int section(double coordinate) { return (int)Math.floor(coordinate / 16); }

    private void adjust(Box box, Box skip, int delta) {
        for (int y = box.y0; y <= box.y1; y++)
            for (int z = box.z0; z <= box.z1; z++)
                for (int x = box.x0; x <= box.x1; x++) {
                    if (skip != null && skip.contains(x, y, z)) continue;
                    var key = new Section(x, y, z);
                    int count = counts.getOrDefault(key, 0) + delta;
                    if (count == 0) counts.remove(key);
                    else counts.put(key, count);
                    if (count == 0 || count == delta) changed = true;
                }
    }

    boolean finish() {
        while (previous.size() > size) adjust(previous.removeLast(), null, -1);
        return changed;
    }

    Set<Section> sections() { return counts.keySet(); }
    AABB movingBounds() { return new AABB(x0, y0, z0, x1, y1, z1); }
}
