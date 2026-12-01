package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.packages.world.PackageSableCollisionCoordinates;
import dev.ryanhcode.sable.api.block.BlockSubLevelCollisionShape;
import dev.ryanhcode.sable.api.block.BlockSubLevelDynamicCollider;
import dev.ryanhcode.sable.api.physics.collider.VoxelColliderData;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.util.*;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import static com.iridium126.createmanaindustry.client.allaystorm.StormMovingTerrain.*;

/** Owner-thread view of Sable's plot chunks. Motion never invalidates local occupancy. */
final class StormSableTerrain implements StormMovingTerrain.Source {
    private static final int UNKNOWN = 1;
    private final ClientLevel level;
    private final Map<UUID, Source> sources = new LinkedHashMap<>();
    private final BlockPos.MutableBlockPos storagePos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos contextPos = new BlockPos.MutableBlockPos();
    private final Vector3d scratch = new Vector3d();
    private final DynamicProbe dynamic = new DynamicProbe();
    private int[] geometry = new int[0];
    private boolean dirty;
    private int cursor, stamp;
    private long tick = Long.MIN_VALUE;
    private Snapshot snapshot = EMPTY;

    StormSableTerrain(ClientLevel level) { this.level = level; }

    private static final class SectionData {
        final LevelChunkSection chunk;
        final AABB bounds;
        final BitSet cells = new BitSet(4096);
        List<Leaf> leaves;
        int index;
        boolean unknown;

        SectionData(LevelChunkSection chunk, AABB bounds) {
            this.chunk = chunk;
            this.bounds = bounds;
            if (chunk != null && chunk.hasOnlyAir()) leaves = List.of();
        }

        void invalidate() {
            cells.clear(); index = 0; unknown = false;
            leaves = chunk != null && chunk.hasOnlyAir() ? List.of() : null;
        }
    }

    private static final class Source {
        final ClientSubLevel sub;
        final BlockPos anchor;
        final Map<StormCollisionPages.Section, SectionData> sections = new LinkedHashMap<>();
        AABB local, swept;
        Pose previous, current;
        int start, capacity, words, stamp, loadedChunks = -1;
        int[] packed = new int[0];
        long surveyTick = Long.MIN_VALUE;
        float angle;
        boolean ready, seen, surveying, oversized, geometryDirty = true;

        Source(ClientSubLevel sub, BlockPos anchor) { this.sub = sub; this.anchor = anchor.immutable(); }
    }

    @Override public Snapshot sample(AABB demand, long now, long budget) {
        if (demand == null) return EMPTY;
        // GL may issue multiple passes for the same game tick. Only the first owns the motion.
        if (tick == now) return snapshot;
        long deadline = System.nanoTime() + budget;
        var container = SubLevelContainer.getContainer(level);
        sources.values().forEach(source -> source.seen = false);
        if (container != null) for (ClientSubLevel sub : container.getAllSubLevels()) {
            try { sampleSource(sub, demand); }
            catch (RuntimeException | LinkageError unavailable) {
                Source source = sources.get(sub.getUniqueId());
                if (source != null && source.sub == sub && source.swept != null && source.swept.intersects(demand)) {
                    source.seen = true;
                    incomplete(source);
                }
            }
        }
        if (sources.values().removeIf(source -> !source.seen)) dirty = true;
        var active = new ArrayList<>(sources.values());
        for (int n = 0; n < active.size() && System.nanoTime() < deadline; n++) {
            Source source = active.get(Math.floorMod(cursor + n, active.size()));
            if (!source.ready || source.oversized) continue;
            try {
                int loaded = source.sub.getPlot().getLoadedChunks().size();
                if(loaded!=source.loadedChunks||now-source.surveyTick>=20){
                    survey(source);
                    source.loadedChunks = loaded;
                    source.surveyTick = now;
                }
                capture(source, Math.min(deadline, System.nanoTime() + 150_000));
            } catch (RuntimeException | LinkageError unavailable) { incomplete(source); }
        }
        cursor++;
        if (dirty) publishGeometry();
        var bodies = new ArrayList<Body>();
        AABB overflow = null;
        for (Source source : active) {
            if (source.words == 0) continue;
            if (bodies.size() >= MAX_BODIES - 1) {
                overflow = overflow == null ? source.swept : overflow.minmax(source.swept);
                continue;
            }
            bodies.add(new Body(source.swept, source.previous, source.current, source.angle, source.stamp, source.start, source.words));
        }
        if (overflow != null) {
            var identity = new Pose(0, 0, 0, new Quaternionf());
            bodies.add(new Body(overflow, identity, identity, 0, stamp, 0, 0));
        }
        tick = now;
        snapshot = pack(bodies, geometry, now % 20 == 0 ? EMPTY : snapshot);
        return snapshot;
    }

    private void sampleSource(ClientSubLevel sub, AABB demand) {
        if (sub.isRemoved() || sub.getPlot() == null) return;
        var plot = sub.getPlot();
        var box = plot.getBoundingBox();
        if (box.minX() > box.maxX() || box.minY() > box.maxY() || box.minZ() > box.maxZ()) return;
        var id = sub.getUniqueId();
        var old = sources.get(id);
        // The plot centre's Y is not the geometry's Y. Use a section-aligned origin near it.
        var center = plot.getCenterBlock();
        BlockPos anchor = old != null && old.sub == sub ? old.anchor
                : new BlockPos(center.getX(), (box.minY() >> 4) << 4, center.getZ());
        AABB local = new AABB(box.minX() - anchor.getX(), box.minY() - anchor.getY(), box.minZ() - anchor.getZ(),
                box.maxX() + 1. - anchor.getX(), box.maxY() + 1. - anchor.getY(), box.maxZ() + 1. - anchor.getZ());
        Pose last = pose(sub.lastPose(), anchor), current = pose(sub.logicalPose(), anchor);
        Quaternionf end = new Quaternionf(current.rotation());
        var q = last.rotation();
        if (q.x()*end.x+q.y()*end.y+q.z()*end.z+q.w()*end.w < 0) end.set(-end.x, -end.y, -end.z, -end.w);
        current = new Pose(current.x(), current.y(), current.z(), end);
        // Arc length bounds every intermediate point's deviation from its starting rotation.
        double chord = Math.sqrt(square(q.x() - end.x) + square(q.y() - end.y)
                + square(q.z() - end.z) + square(q.w() - end.w));
        float angle = (float) (4 * Math.asin(Math.min(1, chord * .5)));
        double radius = Math.sqrt(square(Math.max(Math.abs(local.minX), Math.abs(local.maxX)))
                + square(Math.max(Math.abs(local.minY), Math.abs(local.maxY)))
                + square(Math.max(Math.abs(local.minZ), Math.abs(local.maxZ))));
        AABB swept = worldBounds(local, last).minmax(worldBounds(local, current)).inflate(angle * radius * .5 + .004);
        if (!swept.intersects(demand)) return;
        // Sources beyond the pose table are handled by a bounded unknown region below.
        if (old == null || old.sub != sub) { old = new Source(sub, anchor); sources.put(id, old); dirty = true; }
        boolean ready = sub.isFinalized();
        if (!local.equals(old.local) || ready != old.ready) {
            old.local = local; old.ready = ready; old.sections.clear(); old.surveying = false;
            old.loadedChunks = -1; old.oversized = false; dirty = old.geometryDirty = true;
        }
        if (!current.equals(old.current) || !last.equals(old.previous)) old.stamp = ++stamp;
        old.previous = last; old.current = current; old.angle = angle; old.swept = swept; old.seen = true;
    }

    private void incomplete(Source source) {
        if (!source.ready) return;
        source.ready = false;
        source.previous = source.current;
        source.angle = 0;
        dirty = source.geometryDirty = true;
    }

    private void survey(Source source) {
        var loaded = new HashSet<StormCollisionPages.Section>();
        var plot = source.sub.getPlot();
        for (var holder : plot.getLoadedChunks()) {
            var chunk = holder.getChunk();
            if (chunk == null) continue;
            var pos = chunk.getPos();
            var sections = chunk.getSections();
            for (int index = 0; index < sections.length; index++) {
                int y = chunk.getSectionYFromSectionIndex(index);
                var key = new StormCollisionPages.Section(pos.x, y, pos.z);
                AABB bounds = sectionBounds(source, key);
                if (!bounds.intersects(source.local)) continue;
                loaded.add(key);
                var previous = source.sections.get(key);
                var section = sections[index];
                if (previous == null || previous.chunk != section) {
                    source.sections.put(key, new SectionData(section, bounds)); dirty = source.geometryDirty = true;
                }
            }
        }
        for (var entry : source.sections.entrySet()) if (entry.getValue().chunk != null && !loaded.contains(entry.getKey())) {
            entry.setValue(new SectionData(null, entry.getValue().bounds)); dirty = source.geometryDirty = true;
        }
        if (!source.surveying) {
            source.surveying = true;
            int x0 = Math.floorDiv(source.anchor.getX() + (int) source.local.minX, 16);
            int y0 = Math.floorDiv(source.anchor.getY() + (int) source.local.minY, 16);
            int z0 = Math.floorDiv(source.anchor.getZ() + (int) source.local.minZ, 16);
            int x1 = Math.floorDiv(source.anchor.getX() + (int) source.local.maxX - 1, 16);
            int y1 = Math.floorDiv(source.anchor.getY() + (int) source.local.maxY - 1, 16);
            int z1 = Math.floorDiv(source.anchor.getZ() + (int) source.local.maxZ - 1, 16);
            if ((long)(x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 32768) {
                source.oversized = true; dirty = source.geometryDirty = true; return;
            }
            for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
                var key = new StormCollisionPages.Section(x, y, z);
                source.sections.computeIfAbsent(key, missing -> new SectionData(null, sectionBounds(source, missing)));
            }
            dirty = source.geometryDirty = true;
        }
    }

    private void capture(Source source, long deadline) {
        var plot = source.sub.getPlot();
        var level = plot.getEmbeddedLevelAccessor();
        var center = plot.getCenterBlock();
        for (var entry : source.sections.entrySet()) {
            var part = entry.getValue();
            if (part.leaves != null || part.chunk == null) continue;
            var key = entry.getKey();
            while (part.index < 4096 && System.nanoTime() < deadline) {
                int index = part.index++;
                int x = index & 15, y = index >>> 8, z = (index >>> 4) & 15;
                BlockState state = part.chunk.getBlockState(x, y, z);
                if (state.isAir()) continue;
                storagePos.set(key.x() * 16 + x, key.y() * 16 + y, key.z() * 16 + z);
                PackageSableCollisionCoordinates.contextPosition(storagePos, center, contextPos);
                try {
                    if (occupied(state, level, contextPos)) part.cells.set(index);
                } catch (RuntimeException | LinkageError unreadable) { part.unknown = true; }
            }
            if (part.index < 4096) return;
            part.leaves = part.unknown ? List.of(new Leaf(part.bounds, UNKNOWN)) : boxes(part.bounds, part.cells);
            source.stamp = ++stamp; dirty = source.geometryDirty = true;
        }
    }

    private boolean occupied(BlockState state, LevelReader level, BlockPos pos) {
        if (state.getBlock() instanceof BlockSubLevelDynamicCollider shape) {
            dynamic.clearBoxes();
            shape.buildBoxes(dynamic);
            return dynamic.occupied;
        }
        return !(state.getBlock() instanceof BlockSubLevelCollisionShape shape
                ? shape.getSubLevelCollisionShape(level, state) : state.getCollisionShape(level, pos)).isEmpty();
    }

    private static final class DynamicProbe implements VoxelColliderData {
        boolean occupied;
        @Override public void addBox(Vector3dc min, Vector3dc max) {
            occupied |= min.x() < max.x() && min.y() < max.y() && min.z() < max.z();
        }
        @Override public void clearBoxes() { occupied = false; }
    }

    private void publishGeometry() {
        // Retain each source's address over edits and pose changes. Only growth beyond its
        // reserved range can relocate a source, and it does not shift any other source.
        var ranges = new TreeMap<Integer, Integer>();
        var changed = new ArrayList<Source>();
        for (Source source : sources.values()) {
            if (source.geometryDirty) {
                var leaves = new ArrayList<Leaf>();
                if (!source.ready || !source.surveying || source.oversized) leaves.add(new Leaf(source.local, UNKNOWN));
                else for (SectionData section : source.sections.values()) {
                    if (section.leaves == null) leaves.add(new Leaf(section.bounds, UNKNOWN));
                    else leaves.addAll(section.leaves);
                }
                if (!fits(Math.max(0, leaves.size() * 2 - 1) * NODE_WORDS)) {
                    leaves.clear(); leaves.add(new Leaf(source.local, UNKNOWN));
                }
                source.packed = tree(leaves);
                source.geometryDirty = false;
                source.stamp = ++stamp;
                changed.add(source);
            }
            if (source.packed.length > source.capacity || source.packed.length == 0) source.capacity = 0;
            if (source.capacity != 0) ranges.put(source.start, source.capacity);
        }
        int size = 0;
        for (Source source : sources.values()) {
            int words = source.packed.length;
            source.words = words;
            if (words == 0) continue;
            if (source.capacity == 0) {
                int reserve = Integer.highestOneBit(words - 1) << 1;
                int begin = firstFit(ranges, reserve);
                if (!fits(begin + reserve)) {
                    reserve = words;
                    begin = firstFit(ranges, reserve);
                }
                if (!fits(begin + reserve)) { source.words = -1; continue; }
                source.start = begin;
                source.capacity = reserve;
                ranges.put(begin, reserve);
                changed.add(source);
            }
            size = Math.max(size, source.start + words);
        }
        if (size != geometry.length || !changed.isEmpty()) {
            geometry = Arrays.copyOf(geometry, size);
            for (Source source : changed) if (source.words > 0)
                System.arraycopy(source.packed, 0, geometry, source.start, source.words);
        }
        dirty = false;
    }

    private static int firstFit(TreeMap<Integer,Integer> ranges, int size) {
        int start = 0;
        for (var range : ranges.entrySet()) {
            if (range.getKey() - start >= size) break;
            start = range.getKey() + range.getValue();
        }
        return start;
    }

    @Override public void changed(UUID id, BlockPos position) {
        Source source = sources.get(id);
        if (source == null) return;
        source.loadedChunks = -1;
        for (int y = (position.getY() - 1) >> 4; y <= (position.getY() + 1) >> 4; y++)
            for (int z = (position.getZ() - 1) >> 4; z <= (position.getZ() + 1) >> 4; z++)
                for (int x = (position.getX() - 1) >> 4; x <= (position.getX() + 1) >> 4; x++) {
                    var part = source.sections.get(new StormCollisionPages.Section(x, y, z));
                    if (part != null) part.invalidate();
                }
        source.stamp = ++stamp;
        dirty = source.geometryDirty = true;
    }

    private Pose pose(Pose3dc pose, BlockPos anchor) {
        pose.transformPosition(scratch.set(anchor.getX(), anchor.getY(), anchor.getZ()), scratch);
        return new Pose(scratch.x, scratch.y, scratch.z, new Quaternionf(pose.orientation()).normalize());
    }

    private static AABB sectionBounds(Source source, StormCollisionPages.Section key) {
        double x = key.x() * 16. - source.anchor.getX(), y = key.y() * 16. - source.anchor.getY();
        double z = key.z() * 16. - source.anchor.getZ();
        return new AABB(x, y, z, x + 16, y + 16, z + 16);
    }

    private static AABB worldBounds(AABB b, Pose p) {
        var v = new Vector3d();
        var q = new org.joml.Quaterniond(p.rotation());
        double x0 = Double.POSITIVE_INFINITY, y0 = x0, z0 = x0, x1 = -x0, y1 = x1, z1 = x1;
        for (int i = 0; i < 8; i++) {
            q.transform(v.set((i & 1) == 0 ? b.minX : b.maxX, (i & 2) == 0 ? b.minY : b.maxY,
                    (i & 4) == 0 ? b.minZ : b.maxZ)).add(p.x(), p.y(), p.z());
            x0 = Math.min(x0, v.x); y0 = Math.min(y0, v.y); z0 = Math.min(z0, v.z);
            x1 = Math.max(x1, v.x); y1 = Math.max(y1, v.y); z1 = Math.max(z1, v.z);
        }
        return new AABB(x0, y0, z0, x1, y1, z1);
    }

    private static double square(double v) { return v * v; }
}
