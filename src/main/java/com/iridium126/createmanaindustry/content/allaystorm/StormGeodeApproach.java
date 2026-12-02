package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** One static clearance graph per excavated shaft. The GPU consumes its smoothed turns. */
final class StormGeodeApproach {
    private static final int UNVISITED = -1, BLOCKED = -2;
    private static final Direction[] SIDES = Direction.values();
    private final Predicate<AABB> terrainClear;
    private final Vec3 shaft;
    private final double radiusSquared, mouth;
    private final BlockPos anchor;
    private final int x0, y0, z0, width, depth, layers;
    private int[] parent, distance, component;

    StormGeodeApproach(Predicate<AABB> terrainClear, AABB bounds, Vec3 shaft,
                       double radius, double mouth, BlockPos anchor) {
        this.terrainClear = terrainClear;
        this.shaft = shaft;
        this.radiusSquared = radius * radius;
        this.mouth = mouth;
        this.anchor = anchor;
        x0 = Mth.floor(bounds.minX); y0 = Mth.floor(bounds.minY); z0 = Mth.floor(bounds.minZ);
        width = Mth.floor(bounds.maxX) - x0 + 1;
        depth = Mth.floor(bounds.maxZ) - z0 + 1;
        layers = Mth.floor(bounds.maxY) - y0 + 1;
    }

    List<Integer> route(Vec3 center) {
        Vec3 seat = center.add(0, -.3, 0);
        Vec3 entry = new Vec3(seat.x, mouth, seat.z);
        if (clear(entry, seat)) return List.of();
        int first = index(Mth.floor(entry.x), Mth.floor(entry.y), Mth.floor(entry.z));
        int last = index(Mth.floor(seat.x), Mth.floor(seat.y), Mth.floor(seat.z));
        if (first < 0 || last < 0 || !clear(entry, point(first)) || !clear(point(last), seat)) return null;
        if (parent == null) {
            parent = new int[width * depth * layers];
            Arrays.fill(parent, UNVISITED);
            distance = new int[parent.length];
            component = new int[parent.length];
        }
        if (parent[first] == UNVISITED) flood(first);
        if (parent[last] < 0 || component[first] != component[last]) return null;

        var ascending = new IntArrayList();
        var descending = new IntArrayList();
        int from = first, to = last;
        while (from != to) {
            if (distance[from] >= distance[to]) { ascending.add(from); from = parent[from]; }
            else { descending.add(to); to = parent[to]; }
        }
        ascending.add(from);
        for (int i = descending.size() - 1; i >= 0; i--) ascending.add(descending.getInt(i));
        var turns = new ArrayList<Integer>();
        Vec3 current = entry;
        for (int start = 0; start < ascending.size();) {
            if (clear(current, seat)) break;
            int turn = start;
            while (turn + 1 < ascending.size() && clear(current, point(ascending.getInt(turn + 1)))) turn++;
            current = point(ascending.getInt(turn));
            // The connected suffix remains reachable. Existing local navigation handles it if the wire budget fills.
            if (turns.size() == StormGeodePackets.MAX_WAYPOINTS) break;
            turns.add(pack(current));
            start = turn + 1;
        }
        return List.copyOf(turns);
    }

    private void flood(int first) {
        var queue = new IntArrayFIFOQueue();
        queue.enqueue(first);
        parent[first] = first;
        component[first] = first;
        while (!queue.isEmpty()) {
            int cell = queue.dequeueInt();
            Vec3 from = point(cell);
            int x = Mth.floor(from.x), y = Mth.floor(from.y), z = Mth.floor(from.z);
            for (Direction side : SIDES) {
                int next = index(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ());
                if (next < 0 || parent[next] != UNVISITED) continue;
                Vec3 to = point(next);
                double dx = to.x - shaft.x, dz = to.z - shaft.z;
                if (dx * dx + dz * dz > radiusSquared || !clear(to, to)) {
                    parent[next] = BLOCKED;
                    continue;
                }
                if (!clear(from, to)) continue;
                parent[next] = cell;
                distance[next] = distance[cell] + 1;
                component[next] = first;
                queue.enqueue(next);
            }
        }
    }

    private boolean clear(Vec3 from, Vec3 to) {
        return terrainClear.test(new AABB(from, to).inflate(.17499, 0, .17499).expandTowards(0, .59999, 0));
    }

    private int index(int x, int y, int z) {
        x -= x0; y -= y0; z -= z0;
        return x < 0 || x >= width || y < 0 || y >= layers || z < 0 || z >= depth
                ? -1 : (y * depth + z) * width + x;
    }

    private Vec3 point(int index) {
        return new Vec3(x0 + index % width + .5, y0 + index / (width * depth) + .2,
                z0 + index / width % depth + .5);
    }

    private int pack(Vec3 point) {
        int x = Mth.floor(point.x) - anchor.getX();
        int y = Mth.floor(point.y) - anchor.getY();
        int z = Mth.floor(point.z) - anchor.getZ();
        return (x & 1023) | ((y & 1023) << 10) | ((z & 1023) << 20);
    }
}
