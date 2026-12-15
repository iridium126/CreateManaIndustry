package com.iridium126.createmanaindustry.client.allaystorm;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.joml.Quaternionfc;
import org.lwjgl.system.MemoryUtil;

import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_MOVING_POSE_WORDS;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_MOVING_WORDS;

/** Immutable GPU scene. Pose/BVH rows precede a separately revisioned local geometry range. */
public final class StormMovingTerrain {
    static final int NODE_WORDS = 8, BODY_WORDS = 20, MAX_BODIES = 256;
    public static final Snapshot EMPTY = new Snapshot(new int[0], new int[0]);

    interface Source {
        Snapshot sample(AABB demand, long tick, long budget);
        void changed(UUID id, BlockPos position);
    }

    record Leaf(AABB bounds, int value) {}

    record Pose(double x, double y, double z, Quaternionfc rotation) {}

    record Body(AABB swept, Pose previous, Pose current, float angle, int stamp, int start, int words) {}

    static AABB sweptBounds(AABB local, Pose last, Pose current, float angle) {
        double radius = Math.sqrt(square(Math.max(Math.abs(local.minX), Math.abs(local.maxX)))
                + square(Math.max(Math.abs(local.minY), Math.abs(local.maxY)))
                + square(Math.max(Math.abs(local.minZ), Math.abs(local.maxZ))));
        // Linear translation cancels in the endpoint chord. For a rotating point
        // the interpolation error is bounded by max |p''(t)| / 8 on [0,1].
        // Include a little slack for the shader's normalized small-angle lerp.
        double padding = radius * angle * angle * .126 + .004;
        var q = last.rotation();
        var end = current.rotation();
        boolean yaw = q.x() == 0 && q.z() == 0 && end.x() == 0 && end.z() == 0;
        return worldBounds(local, last).minmax(worldBounds(local, current))
                .inflate(padding, yaw ? .004 : padding, padding);
    }

    private static double square(double value) { return value * value; }

    // Transform the centre once and project the three half-axes onto world XYZ.
    private static AABB worldBounds(AABB b, Pose p) {
        var r = new org.joml.Matrix3d().rotation(new org.joml.Quaterniond(p.rotation()).normalize());
        double x = (b.minX + b.maxX) * .5, y = (b.minY + b.maxY) * .5, z = (b.minZ + b.maxZ) * .5;
        double hx = b.getXsize() * .5, hy = b.getYsize() * .5, hz = b.getZsize() * .5;
        double cx = p.x + r.m00*x + r.m10*y + r.m20*z;
        double cy = p.y + r.m01*x + r.m11*y + r.m21*z;
        double cz = p.z + r.m02*x + r.m12*y + r.m22*z;
        double dx = Math.abs(r.m00)*hx + Math.abs(r.m10)*hy + Math.abs(r.m20)*hz;
        double dy = Math.abs(r.m01)*hx + Math.abs(r.m11)*hy + Math.abs(r.m21)*hz;
        double dz = Math.abs(r.m02)*hx + Math.abs(r.m12)*hy + Math.abs(r.m22)*hz;
        return new AABB(cx-dx, cy-dy, cz-dz, cx+dx, cy+dy, cz+dz);
    }

    public record Snapshot(int[] poses, int[] geometry) {
        public boolean active() { return poses.length != 0; }

        public Upload changesFrom(Snapshot previous) {
            if (!active()) return Upload.EMPTY;
            var patches = new ArrayList<Patch>();
            delta(patches, 0, previous == null ? null : previous.poses, poses);
            delta(patches, STORM_MOVING_POSE_WORDS, previous == null ? null : previous.geometry, geometry);
            return patches.isEmpty() ? Upload.EMPTY : new Upload(List.copyOf(patches));
        }
    }

    public record Upload(List<Patch> patches) {
        public static final Upload EMPTY = new Upload(List.of());

        public int bytes() {
            if (patches.isEmpty()) return 0;
            int words = 0;
            for (Patch patch : patches) words += 2 + patch.length;
            return words * Integer.BYTES;
        }

        public void write(ByteBuffer out) {
            for (Patch patch : patches) {
                out.putInt(patch.offset).putInt(patch.length);
                out.asIntBuffer().put(patch.words, patch.start, patch.length);
                out.position(out.position() + patch.length * Integer.BYTES);
            }
        }
    }

    public record Patch(int offset, int[] words, int start, int length) {
        void upload(int buffer) {
            var data = MemoryUtil.memAlloc(length * Integer.BYTES);
            try {
                data.asIntBuffer().put(words, start, length);
                com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.namedBufferSubData(
                        buffer, (long) offset * Integer.BYTES, data);
            } finally { MemoryUtil.memFree(data); }
        }
    }

    // Skip unchanged runs. Joining short gaps reduces command and DMA overhead.
    private static void delta(List<Patch> patches, int base, int[] previous, int[] next) {
        if (previous == next || next.length == 0) return;
        if (previous == null) {
            patches.add(new Patch(base, next, 0, next.length));
            return;
        }
        int overlap = Math.min(previous.length, next.length);
        int start = Arrays.mismatch(previous, next);
        if (start < 0 || start >= next.length) return;
        while (start < next.length) {
            int end = start + 1, scan = end;
            while (scan < overlap && scan - end < 32) {
                if (previous[scan] != next[scan]) end = scan + 1;
                scan++;
            }
            if (scan >= overlap && next.length > overlap) end = next.length;
            patches.add(new Patch(base + start, next, start, end - start));
            while (scan < overlap && previous[scan] == next[scan]) scan++;
            start = scan;
            if (end == next.length || start >= next.length) break;
        }
    }

    static Snapshot pack(List<Body> bodies, int[] geometry) {
        return pack(bodies, geometry, EMPTY);
    }

    static Snapshot pack(List<Body> bodies, int[] geometry, Snapshot topology) {
        if (bodies.isEmpty()) return new Snapshot(new int[0], geometry);
        int nodeWords = (bodies.size() * 2 - 1) * NODE_WORDS;
        int[] nodes;
        if (topology.active() && topology.poses[0] == nodeWords) {
            nodes = Arrays.copyOfRange(topology.poses, 4, 4 + nodeWords);
            refit(bodies, nodes, 0);
        } else {
            var world = new ArrayList<Leaf>(bodies.size());
            for (int i = 0; i < bodies.size(); i++) world.add(new Leaf(bodies.get(i).swept, i));
            nodes = tree(world);
        }
        int bodyStart = 4 + nodes.length;
        int[] poses = new int[bodyStart + bodies.size() * BODY_WORDS];
        poses[0] = nodes.length;
        poses[1] = bodyStart;
        System.arraycopy(nodes, 0, poses, 4, nodes.length);
        for (int i = 0; i < bodies.size(); i++) {
            Body body = bodies.get(i);
            int at = bodyStart + i * BODY_WORDS;
            Pose a = body.previous, b = body.current;
            point(poses, at, a.x, a.y, a.z);
            poses[at + 3] = STORM_MOVING_POSE_WORDS + body.start;
            point(poses, at + 4, b.x, b.y, b.z);
            poses[at + 7] = body.words;
            quaternion(poses, at + 8, a.rotation);
            quaternion(poses, at + 12, b.rotation);
            poses[at + 16] = bits(body.angle);
            poses[at + 17] = body.stamp;
        }
        return new Snapshot(poses, geometry);
    }

    private static AABB refit(List<Body> bodies, int[] nodes, int at) {
        int value = nodes[at + 7];
        AABB bounds;
        if (value >= 0) bounds = bodies.get(value).swept;
        else {
            int left = at + NODE_WORDS;
            bounds = refit(bodies, nodes, left).minmax(refit(bodies, nodes, nodes[left + 3]));
        }
        point(nodes, at, bounds.minX, bounds.minY, bounds.minZ);
        point(nodes, at + 4, bounds.maxX, bounds.maxY, bounds.maxZ);
        return bounds;
    }

    static boolean fits(int words) { return words <= STORM_MOVING_WORDS - STORM_MOVING_POSE_WORDS; }

    static int[] tree(List<Leaf> leaves) {
        if (leaves.isEmpty()) return new int[0];
        int[] words = new int[(leaves.size() * 2 - 1) * NODE_WORDS];
        tree(leaves, 0, leaves.size(), words, 0);
        return words;
    }

    private static int tree(List<Leaf> leaves, int first, int end, int[] words, int at) {
        AABB bounds = leaves.get(first).bounds;
        for (int i = first + 1; i < end; i++) bounds = bounds.minmax(leaves.get(i).bounds);
        point(words, at, bounds.minX, bounds.minY, bounds.minZ);
        point(words, at + 4, bounds.maxX, bounds.maxY, bounds.maxZ);
        int next = at + NODE_WORDS;
        if (end - first == 1) words[at + 7] = leaves.get(first).value;
        else {
            words[at + 7] = -1;
            double x = bounds.getXsize(), y = bounds.getYsize(), z = bounds.getZsize();
            Comparator<Leaf> order = x >= Math.max(y, z) ? Comparator.comparingDouble(l -> l.bounds.minX + l.bounds.maxX)
                    : y >= z ? Comparator.comparingDouble(l -> l.bounds.minY + l.bounds.maxY)
                    : Comparator.comparingDouble(l -> l.bounds.minZ + l.bounds.maxZ);
            leaves.subList(first, end).sort(order);
            int mid = (first + end) >>> 1;
            next = tree(leaves, mid, end, words, tree(leaves, first, mid, words, next));
        }
        words[at + 3] = next;
        return next;
    }

    static List<Leaf> boxes(AABB bounds, BitSet occupied) {
        BitSet left = (BitSet) occupied.clone();
        var result = new ArrayList<Leaf>();
        for (int cell = left.nextSetBit(0); cell >= 0; cell = left.nextSetBit(cell + 1)) {
            int x = cell & 15, y = cell >>> 8, z = (cell >>> 4) & 15;
            int dx = 1, dz = 1, dy = 1;
            while (x + dx < 16 && left.get(cell + dx)) dx++;
            while (z + dz < 16 && left.nextClearBit(cell + dz * 16) >= cell + dz * 16 + dx) dz++;
            while (y + dy < 16) {
                int row = cell + dy * 256, end = row + dz * 16;
                while (row < end && left.nextClearBit(row) >= row + dx) row += 16;
                if (row != end) break;
                dy++;
            }
            for (int h = 0; h < dy; h++) for (int d = 0; d < dz; d++) {
                int row = cell + h * 256 + d * 16;
                left.clear(row, row + dx);
            }
            result.add(new Leaf(new AABB(bounds.minX + x, bounds.minY + y, bounds.minZ + z,
                    bounds.minX + x + dx, bounds.minY + y + dy, bounds.minZ + z + dz), 0));
        }
        return result;
    }

    private static void point(int[] words, int at, double x, double y, double z) {
        words[at] = bits(x); words[at + 1] = bits(y); words[at + 2] = bits(z);
    }

    private static void quaternion(int[] words, int at, Quaternionfc q) {
        point(words, at, q.x(), q.y(), q.z());
        words[at + 3] = bits(q.w());
    }

    private static int bits(double value) { return Float.floatToRawIntBits((float) value); }

    private StormMovingTerrain() {}
}
