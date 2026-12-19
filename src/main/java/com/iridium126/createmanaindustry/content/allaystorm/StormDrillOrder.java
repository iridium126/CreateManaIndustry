package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** A shaft owns one cursor for its entire excavation, including new layers and retries. */
final class StormDrillOrder {
    private static final int STRIDE = 5;
    private final Long2IntOpenHashMap ranks = new Long2IntOpenHashMap();
    private final List<BlockPos> columns;
    private final List<BlockPos> rim;
    private int next;

    StormDrillOrder(Vec3 shaft, double radius) {
        int minX = Mth.floor(shaft.x - radius), maxX = Mth.floor(shaft.x + radius);
        int minZ = Mth.floor(shaft.z - radius), maxZ = Mth.floor(shaft.z + radius);
        var ordered = new ArrayList<BlockPos>();
        for (int dz = 0; dz < STRIDE; dz++) for (int dx = 0; dx < STRIDE; dx++)
            for (int z = minZ + dz; z <= maxZ; z += STRIDE)
                for (int x = minX + dx; x <= maxX; x += STRIDE) {
                    double rx = x + .5 - shaft.x, rz = z + .5 - shaft.z;
                    if (rx * rx + rz * rz > radius * radius) continue;
                    var column = new BlockPos(x, 0, z);
                    ranks.put(column.asLong(), ordered.size());
                    ordered.add(column);
                }
        columns = List.copyOf(ordered);

        // One exterior layer including diagonal neighbours of the discretized disk.
        var border = new ArrayList<BlockPos>();
        for (int z = minZ - 1; z <= maxZ + 1; z++)
            for (int x = minX - 1; x <= maxX + 1; x++) {
                if (ranks.containsKey(BlockPos.asLong(x, 0, z))) continue;
                if (touchesDisk(x, z)) border.add(new BlockPos(x, 0, z));
            }
        rim = List.copyOf(border);
    }

    private boolean touchesDisk(int x, int z) {
        for (int dz = -1; dz <= 1; dz++)
            for (int dx = -1; dx <= 1; dx++)
                if (ranks.containsKey(BlockPos.asLong(x + dx, 0, z + dz))) return true;
        return false;
    }

    List<BlockPos> columns() { return columns; }

    List<BlockPos> rim() { return rim; }

    int priority(BlockPos target) {
        int distance = rank(target) - next;
        return distance < 0 ? distance + columns.size() : distance;
    }

    void dispatched(BlockPos target) {
        next = rank(target) + 1;
        if (next == columns.size()) next = 0;
    }

    private int rank(BlockPos target) {
        return ranks.get(BlockPos.asLong(target.getX(), 0, target.getZ()));
    }
}
