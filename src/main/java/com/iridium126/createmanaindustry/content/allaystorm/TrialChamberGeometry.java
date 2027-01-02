package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.List;
import java.util.ArrayList;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;

/** Vertical swept volume, indexed by XZ. All live changes are single-bit edits. */
final class TrialChamberGeometry extends ExcavationVolume {
    static final int MARGIN = 2;
    // A sphere can first touch an adjacent wall up to four columns away.
    static final int APRON = 4;
    final List<Column> order;
    final List<Column> survey;
    final BlockPos anchor;
    final double radius, axis;
    final int top, bottom;


    TrialChamberGeometry(List<BlockPos> blocks) {
        if (blocks.isEmpty()) throw new IllegalArgumentException("Empty trial chamber");
        int lx = Integer.MAX_VALUE, ly = lx, lz = lx, hx = Integer.MIN_VALUE, hy = hx, hz = hx;
        double sx = 0, sz = 0, xx = 0, xz = 0, zz = 0;
        var base = blocks.getFirst();
        for (var p : blocks) {
            cargo.add(p.asLong());
            int x = p.getX(), y = p.getY(), z = p.getZ();
            lx = Math.min(lx, x); ly = Math.min(ly, y); lz = Math.min(lz, z);
            hx = Math.max(hx, x); hy = Math.max(hy, y); hz = Math.max(hz, z);
            double dx = x - base.getX(), dz = z - base.getZ();
            sx += dx; sz += dz; xx += dx * dx; xz += dx * dz; zz += dz * dz;
            var column = column(x, z);
            column.roof = Math.max(column.roof, y);
            column.floor = Math.min(column.floor, y);
        }
        bottom = ly;
        top = hy;
        anchor = new BlockPos((lx + hx) >> 1, (ly + hy) >> 1, (lz + hz) >> 1);
        radius = Math.hypot(hx - lx + 2, hz - lz + 2) * .5 + MARGIN;
        // Principal horizontal axis of the actual shell, including diagonal layouts.
        axis = .5 * Math.atan2(2 * (xz - sx * sz / blocks.size()),
                xx - zz - (sx * sx - sz * sz) / blocks.size());
        // Dilate the original projection once. Cut below the outer edges, never tunnel
        // under a flat floor. Gaps between stacked wings are part of the swept volume.
        for (var c : List.copyOf(columns.values())) {
            for (int dx = -MARGIN; dx <= MARGIN; dx++) for (int dz = -MARGIN; dz <= MARGIN; dz++) {
                var neighbor = column(c.x + dx, c.z + dz);
                if (!neighbor.projected()) neighbor.floor = Math.min(neighbor.floor, c.floor - 1);
            }
        }
        order = List.copyOf(columns.values());
        // Dilate only the boundary, once. Opposite lips meet in gaps <= 2 * APRON.
        for (var c : order) {
            if (c.projected()) continue;
            for (int dx = -APRON; dx <= APRON; dx++) for (int dz = -APRON; dz <= APRON; dz++) {
                if (dx * dx + dz * dz > APRON * APRON) continue;
                var edge = column(c.x + dx, c.z + dz);
                if (edge.floor == Integer.MAX_VALUE) edge.optional = true;
                if (edge.optional) edge.floor = Math.min(edge.floor, c.floor);
            }
        }
        survey = List.copyOf(columns.values());
    }

    record Exterior(BlockPos cell, BlockPos entry) {
        List<Integer> route(BlockPos anchor, int mouth) {
            if (entry.equals(cell)) return List.of();
            var origin = anchor.atY(mouth);
            return List.of(StormSeatRoutes.pack(entry.atY(mouth), origin),
                    StormSeatRoutes.pack(entry, origin));
        }
    }

    // Only exposed faces. An overhanging lip may require a short horizontal
    // approach from the next open column. Never flood through doors into rooms.
    List<Exterior> exterior(List<BlockPos> bricks) {
        var seen = new LongOpenHashSet();
        var result = new ArrayList<Exterior>();
        for (var brick : bricks) for (var side : Direction.values()) {
            var p = brick.relative(side);
            var c = at(p);
            if (c == null || c.floor > p.getY() || cargo.contains(p.asLong())) continue;
            var entry = p;
            if (c.roof >= p.getY()) {
                if (side.getAxis().isVertical()) continue;
                entry = p.relative(side);
                var next = at(entry);
                if (next == null || next.floor > p.getY() || next.roof >= p.getY()) continue;
            }
            if (seen.add(p.asLong())) result.add(new Exterior(p, entry));
        }
        // A deterministic spatial sample when the seat limit binds.
        result.sort(java.util.Comparator.comparingLong(e ->
                it.unimi.dsi.fastutil.HashCommon.mix(e.cell.subtract(anchor).asLong())));
        return result;
    }

    // Bottom voxel of each column of the real sphere. A box sweep hits the
    // corners of a previous crater several blocks before the sphere reaches it.
    private static final List<BlockPos> HULL = StormSphere.CELLS.stream()
            .filter(p -> !StormSphere.CELLS.contains(p.below())).toList();

    interface Height { int at(int x, int z); }
    BlockPos contact(BlockPos aim, Height outside) {
        int highest = Integer.MIN_VALUE, nearest = Integer.MAX_VALUE;
        BlockPos hit = null;
        for (var offset : HULL) {
            int x = aim.getX() + offset.getX(), z = aim.getZ() + offset.getZ();
            var c = columns.get(BlockPos.asLong(x, 0, z));
            int y = c == null ? (outside == null ? Integer.MIN_VALUE : outside.at(x, z))
                    : Math.max(c.roof, c.floor + c.rock.length() - 1);
            if (y == Integer.MIN_VALUE) continue;
            int height = y - offset.getY();
            int lateral = offset.getX() * offset.getX() + offset.getZ() * offset.getZ();
            if (height < highest || height == highest && lateral >= nearest) continue;
            highest = height;
            nearest = lateral;
            hit = new BlockPos(x, y, z);
        }
        return hit;
    }

}
