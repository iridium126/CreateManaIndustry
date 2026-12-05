package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionCache;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.RenderTerrain;
import com.iridium126.createmanaindustry.dimension.AllvrDimensions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.nio.IntBuffer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import static com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.*;

/** Supplies opaque native-world mesh candidates. The pack's live voxels arbitrate every lookup. */
public final class IterationRpTraceTerrain implements AutoCloseable {
    private static final long CAPTURE_NANOS = 180_000;
    private static final int[][] FACES = {{0,4,6,2}, {1,3,7,5}, {0,1,5,4}, {2,6,7,3}, {0,2,3,1}, {4,5,7,6}};
    private static final int[] INDICES = {0,1,2,0,2,3};
    private static final float[] EMPTY_MESH = new float[0];
    private static IterationRpTraceTerrain active;
    private final ClientLevel level;
    private final IterationRpDxr device;
    private final StormCollisionCache cache = new StormCollisionCache();
    private final StormCollisionCache.Cursor cursor = cache.cursor();
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();
    private final Map<Section, Mesh> meshes = new HashMap<>();
    private final java.util.ArrayDeque<Integer> ids = new java.util.ArrayDeque<>();
    private Section focus;
    private int id, x, y, z;
    private int cameraX, cameraY, cameraZ;
    private record Mesh(int id, long revision) {}

    IterationRpTraceTerrain(ClientLevel level, IterationRpDxr device) {
        this.level = level;
        this.device = device;
        active = this;
    }

    private final StormCollisionCache.Source source = new StormCollisionCache.Source() {
        @Override public boolean loaded(Section key) {
            return level.getChunkSource().getChunk(key.x(), key.z(), ChunkStatus.FULL, false) != null;
        }

        @Override public Page snapshot(Section key, long revision) {
            var chunk = level.getChunkSource().getChunk(key.x(), key.z(), ChunkStatus.FULL, false);
            if (chunk == null) return null;
            int index = chunk.getSectionIndexFromSectionY(key.y());
            return index >= 0 && index < chunk.getSections().length && chunk.getSections()[index].hasOnlyAir()
                    ? new Page(revision, AIR, null) : null;
        }

        @Override public boolean solid(Section key, int index) {
            position.set(key.x() * 16 + (index & 15), key.y() * 16 + (index >>> 8), key.z() * 16 + ((index >>> 4) & 15));
            var state = level.getBlockState(position);
            return state.getFluidState().isEmpty() && !state.hasBlockEntity() && state.getLightEmission() == 0
                    && RenderTerrain.opaque(level, position, state);
        }
    };

    void prepare(Vec3 camera) {
        int cx = (int) Math.floor(camera.x), cy = (int) Math.floor(camera.y), cz = (int) Math.floor(camera.z);
        cameraX = cx;
        cameraY = cy;
        cameraZ = cz;
        var section = new Section(cx >> 4, cy >> 4, cz >> 4);
        if (!section.equals(focus)) {
            focus = section;
            var requested = new ArrayList<Section>();
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) for (int dy = -1; dy <= 1; dy++) {
                int sy = section.y() + dy;
                if (sy * 16 >= level.getMinBuildHeight() && sy * 16 < level.getMaxBuildHeight())
                    requested.add(new Section(section.x() + dx, sy, section.z() + dz));
            }
            requested.sort(Comparator.comparingInt(key -> Math.abs(key.x() - section.x())
                    + Math.abs(key.y() - section.y()) + Math.abs(key.z() - section.z())));
            cache.demand(new LinkedHashSet<>(requested));
        }
        if (Math.abs((long) cx - x) > 256 || Math.abs((long) cy - y) > 256 || Math.abs((long) cz - z) > 256) {
            x = cx & ~15;
            y = cy & ~15;
            z = cz & ~15;
            meshes.forEach((key, mesh) -> device.update(mesh.id, mesh.revision, EMPTY_MESH, transform(key)));
        }
        cache.capture(source, CAPTURE_NANOS);
        var changes = cursor.poll();
        if (changes == null) return;
        for (var change : changes.entries()) {
            Section key = change.section();
            var page = change.page();
            Mesh old = meshes.get(key);
            float[] vertices = page == null || page.kind() == AIR || page.kind() == UNKNOWN ? EMPTY_MESH : triangles(page);
            if (vertices.length == 0) {
                if (old != null) {
                    device.remove(old.id);
                    ids.addLast(old.id);
                    meshes.remove(key);
                }
                continue;
            }
            int instance = old != null ? old.id : ids.isEmpty() ? id++ : ids.removeFirst();
            device.update(instance, page.revision(), vertices, transform(key));
            meshes.put(key, new Mesh(instance, page.revision()));
        }
    }

    int x() { return x; }
    int y() { return y; }
    int z() { return z; }
    int cameraX() { return cameraX; }
    int cameraY() { return cameraY; }
    int cameraZ() { return cameraZ; }
    long version() { return cache.version(); }
    boolean hasGeometry() { return !meshes.isEmpty(); }

    void coverage(IntBuffer data) {
        int x = focus.x() - 2, y = focus.y() - 1, z = focus.z() - 2;
        data.put(x).put(y).put(z).put(0);
        for (int dy = 0; dy < 3; dy++) for (int dz = 0; dz < 5; dz++) for (int dx = 0; dx < 5; dx++) {
            var key = new Section(x + dx, y + dy, z + dz);
            Page page = cache.fresh(key);
            boolean empty = page != null && page.kind() == AIR;
            boolean resident = empty || (page != null && meshes.containsKey(key));
            data.put(resident ? 1 : 0).put(0);
            if (!resident || empty) for (int i = 0; i < WORDS; i++) data.put(0);
            else if (page.words() == null) for (int i = 0; i < WORDS; i++) data.put(-1);
            else data.put(page.words());
        }
        data.flip();
    }

    private float[] transform(Section key) {
        return new float[]{1,0,0,key.x() * 16 - x, 0,1,0,key.y() * 16 - y, 0,0,1,key.z() * 16 - z};
    }

    private static float[] triangles(Page page) {
        boolean[] cells = new boolean[4096];
        for (int i = 0; i < cells.length; i++) cells[i] = page.solid(i & 15, i >>> 8, (i >>> 4) & 15);
        int size = 0;
        float[] mesh = new float[36 * 3 * 4];
        for (int i = 0; i < cells.length; i++) {
            if (!cells[i]) continue;
            int x = i & 15, y = i >>> 8, z = (i >>> 4) & 15;
            int next = i + 1;
            while ((next & ~15) == (i & ~15) && cells[next]) next++;
            Arrays.fill(cells, i, next, false);
            int xEnd = x + next - i;
            if (size == mesh.length) mesh = Arrays.copyOf(mesh, mesh.length * 2);
            for (int[] face : FACES) for (int vertex : INDICES) {
                int corner = face[vertex];
                mesh[size++] = (corner & 1) == 0 ? x : xEnd;
                mesh[size++] = (corner & 2) == 0 ? y : y + 1;
                mesh[size++] = (corner & 4) == 0 ? z : z + 1;
            }
        }
        return Arrays.copyOf(mesh, size);
    }

    public static void blockChanged(ClientLevel level, BlockPos pos) {
        var trace = active;
        if (trace == null || trace.level != level) return;
        int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++)
            trace.cache.dirty(new Section(x + dx, y + dy, z + dz));
    }

    public static void chunkChanged(ClientLevel level, int x, int z) {
        var trace = active;
        if (trace == null || trace.level != level) return;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) trace.cache.dirtyColumn(x + dx, z + dz);
    }

    public static void cubeChanged() {
        var trace = active;
        if (trace != null && AllvrDimensions.isAllay(trace.level)) {
            trace.cache.demand(java.util.Set.of());
            trace.focus = null;
        }
    }

    @Override public void close() {
        if (active == this) active = null;
    }
}
