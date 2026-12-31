package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/** One index entry per loaded section. Only the mutable NeoForge detonation list needs positions. */
final class BlastSections {
    private BlastSections() {}
    record Key(int x, int y, int z) {}

    static int bit(BlockPos pos) {
        return (pos.getX() & 15) | ((pos.getZ() & 15) << 4) | ((pos.getY() & 15) << 8);
    }

    static final class Section {
        final Key key;
        final int kind;
        final int baseX, baseY, baseZ;
        final BitSet candidates = new BitSet(4096);
        final BitSet approved = new BitSet(4096);
        final BitSet[] waves;
        boolean paletteChecked, simplePalette;

        Section(Key key, int kind, int bands) {
            this.key = key;
            this.kind = kind;
            baseX = key.x << 4;
            baseY = key.y << 4;
            baseZ = key.z << 4;
            waves = new BitSet[bands];
            if (bands == 1) waves[0] = approved;
        }

        long cell(int bit) {
            return BlockPos.asLong(baseX + (bit & 15), baseY + ((bit >> 8) & 15), baseZ + ((bit >> 4) & 15));
        }

        double distanceSqr(Vec3 point) { return point.distanceToSqr(baseX + 8, baseY + 8, baseZ + 8); }

        /** Solve the sphere once per X span. Skip air/liquid before allocating any event entries. */
        void scan(BlastShape shape, LevelChunkSection data) {
            boolean ground = shape instanceof BlastShape.GroundShape;
            double radius2 = (double) shape.radius * shape.radius * shape.outer;
            double cx = shape.point.x - baseX - .5;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                int from = 0, to = 15;
                if (kind != BlastShape.SECTION_FULL) {
                    double dy = baseY + y + .5 - shape.point.y, dz = baseZ + z + .5 - shape.point.z;
                    double rem = radius2 - dy * dy - dz * dz;
                    if (rem < 0) continue;
                    double dx = Math.sqrt(rem);
                    from = Math.max(0, Mth.ceil(cx - dx));
                    to = Math.min(15, Mth.floor(cx + dx));
                    if (from > to) continue;
                }
                int row = y << 8 | z << 4;
                if (!ground) candidates.set(row + from, row + to + 1);
                else for (int x = from; x <= to; x++) {
                    var state = data.getBlockState(x, y, z);
                    if (!state.isAir() && !state.liquid()) candidates.set(row + x);
                }
            }
        }
    }

    static final class Plan {
        final List<Section> sections;
        final Long2ObjectOpenHashMap<Section> index;
        final int full, partial, skip, bands;
        private final BlastShape shape;

        Plan(List<Section> sections, BlastShape shape, int full, int partial, int skip, int bands) {
            this.sections = sections;
            this.shape = shape;
            this.full = full;
            this.partial = partial;
            this.skip = skip;
            this.bands = bands;
            index = new Long2ObjectOpenHashMap<>(sections.size());
            for (var s : sections) index.put(SectionPos.asLong(s.key.x, s.key.y, s.key.z), s);
        }

        void forEach(Consumer<BlockPos> consumer) {
            for (var s : sections)
                for (int b = s.candidates.nextSetBit(0); b >= 0; b = s.candidates.nextSetBit(b + 1))
                    consumer.accept(BlockPos.of(s.cell(b)));
        }

        int candidates() {
            int count = 0;
            for (var section : sections) count += section.candidates.cardinality();
            return count;
        }
        int approved() {
            int count = 0;
            for (var section : sections) count += section.approved.cardinality();
            return count;
        }

        boolean approve(BlockPos pos) {
            var section = index.get(SectionPos.asLong(pos));
            int b = bit(pos);
            if (section == null || !section.candidates.get(b)) return false;
            section.approved.set(b);
            if (bands > 1) {
                int band = Math.min(bands - 1, (int)(bands * Math.sqrt(pos.distToCenterSqr(shape.point)) / shape.radius));
                if (section.waves[band] == null) section.waves[band] = new BitSet(4096);
                section.waves[band].set(b);
            }
            return true;
        }

        boolean rejected(BlockPos pos) {
            var s = index.get(SectionPos.asLong(pos));
            return s != null && s.candidates.get(bit(pos)) && !s.approved.get(bit(pos));
        }
    }

    static Plan plan(ServerLevel level, BlastShape shape) {
        int minSX = shape.minX() >> 4, maxSX = shape.maxX() >> 4;
        int minSZ = shape.minZ() >> 4, maxSZ = shape.maxZ() >> 4;
        int minSY = Math.max(level.getMinBuildHeight() >> 4, shape.shapeMinY() >> 4);
        int maxSY = Math.min((level.getMaxBuildHeight() - 1) >> 4, shape.shapeMaxY() >> 4);
        int bands = shape instanceof BlastShape.GroundShape && shape.radius >= 4 ? 8 : 1;
        var sections = new ArrayList<Section>();
        int full = 0, partial = 0, skip = 0;
        for (int sx = minSX; sx <= maxSX; sx++) for (int sz = minSZ; sz <= maxSZ; sz++) {
            var chunk = level.getChunkSource().getChunkNow(sx, sz);
            if (chunk == null) continue;
            for (int sy = minSY; sy <= maxSY; sy++) {
                int kind = shape.sectionKind(sx, sy, sz);
                if (kind == BlastShape.SECTION_SKIP) { skip++; continue; }
                var data = chunk.getSection(level.getSectionIndexFromSectionY(sy));
                if (data.hasOnlyAir()) continue;
                var section = new Section(new Key(sx, sy, sz), kind, bands);
                section.scan(shape, data);
                if (section.candidates.isEmpty()) continue;
                sections.add(section);
                if (kind == BlastShape.SECTION_FULL) full++;
                else partial++;
            }
        }
        sections.sort(Comparator.comparingDouble(section -> section.distanceSqr(shape.point)));
        return new Plan(sections, shape, full, partial, skip, bands);
    }
}
