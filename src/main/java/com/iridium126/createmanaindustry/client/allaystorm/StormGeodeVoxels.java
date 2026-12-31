package com.iridium126.createmanaindustry.client.allaystorm;

import java.nio.ByteBuffer;
import net.minecraft.world.phys.Vec3;

/** A launch owns one compact plot snapshot. X is contiguous, as in a GL 3D texture. */
public final class StormGeodeVoxels {
    public static final byte BASALT = 1, CALCITE = 2, AMETHYST = 3, BUD = 4;
    // Natural generation accepts offsets from -32 to +32, with buds on the shell.
    private static final int MAX_SIDE = 72;
    final int x, y, z, chunks;
    public final int width, height, depth;
    private final byte[] cells;

    public StormGeodeVoxels(int x, int y, int z, int width, int height, int depth, int chunks) {
        if (!supported(width, height, depth)) throw new IllegalArgumentException("Invalid geode bounds");
        this.x = x;
        this.y = y;
        this.z = z;
        this.width = width;
        this.height = height;
        this.depth = depth;
        this.chunks = chunks;
        cells = new byte[width * height * depth];
    }

    static boolean supported(int width, int height, int depth) {
        return width > 0 && height > 0 && depth > 0
                && width <= MAX_SIDE && height <= MAX_SIDE && depth <= MAX_SIDE;
    }

    boolean matches(int x, int y, int z, int width, int height, int depth, int chunks) {
        return this.x == x && this.y == y && this.z == z && this.chunks == chunks
                && this.width == width && this.height == height && this.depth == depth;
    }

    /** Build in plot coordinates, then publish the snapshot without further writes. */
    public void occupy(int x, int y, int z) {
        occupy(x, y, z, AMETHYST);
    }

    public void occupy(int x, int y, int z, byte mineral) {
        cells[((z - this.z) * height + y - this.y) * width + x - this.x] = mineral;
    }

    public boolean solid(int x, int y, int z) {
        return x >= 0 && x < width && y >= 0 && y < height && z >= 0 && z < depth
                && cells[(z * height + y) * width + x] != 0;
    }

    public void write(ByteBuffer target) { target.put(cells).flip(); }

    /** Trim isolated projections on each axis, keeping hollow shells at their exterior size. */
    public float visualRadius(Vec3 scale) {
        int[] xs = new int[width], ys = new int[height], zs = new int[depth];
        int count = 0;
        for (int z = 0; z < depth; z++) for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            if (!solid(x, y, z)) continue;
            xs[x]++;
            ys[y]++;
            zs[z]++;
            count++;
        }
        if (count == 0) return 0;
        int tail = count / 400;
        double a = span(xs, tail) * scale.x, b = span(ys, tail) * scale.y, c = span(zs, tail) * scale.z;
        return (float) ((a + b + c + Math.max(a, Math.max(b, c))) * .125);
    }

    private static int span(int[] counts, int tail) {
        int low = 0, high = counts.length - 1, skip = tail;
        while (counts[low] <= skip) skip -= counts[low++];
        while (counts[high] <= tail) tail -= counts[high--];
        return high - low + 1;
    }

    /** Subtract the large storage coordinates before converting any position to float. */
    public Vec3 pivot(double px, double py, double pz) { return new Vec3(px - x, py - y, pz - z); }

    /** Farthest occupied corner from the Sable pivot, including asymmetric protrusions. */
    public float radius(Vec3 pivot, Vec3 scale) {
        double max = 0;
        for (int z = 0; z < depth; z++) for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            if (!solid(x, y, z)) continue;
            double dx = (Math.abs(x + .5 - pivot.x) + .5) * scale.x;
            double dy = (Math.abs(y + .5 - pivot.y) + .5) * scale.y;
            double dz = (Math.abs(z + .5 - pivot.z) + .5) * scale.z;
            max = Math.max(max, dx * dx + dy * dy + dz * dz);
        }
        return (float) Math.sqrt(max);
    }

    /** Standalone command preview uses the crafted StormSphere lattice. */
    public static StormGeodeVoxels preview() {
        var grid = new StormGeodeVoxels(-4, -4, -4, 9, 9, 9, 0);
        for (int z = -4; z <= 4; z++) for (int y = -4; y <= 4; y++) for (int x = -4; x <= 4; x++)
            if (x*x + y*y + z*z <= 16) grid.occupy(x, y, z);
        return grid;
    }
}
