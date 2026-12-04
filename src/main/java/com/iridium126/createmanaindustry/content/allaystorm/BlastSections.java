package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * Section classification and approved-cell bitmaps for one {@link BlastShape}.
 *
 * <p>Classification is pure math and runs on the impact tick. World access is deliberately
 * deferred to the first commit of each section, so no full bounding-box snapshot is built.
 */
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
        /** Candidate cells; {@code null} means the whole 4096-cell section is a candidate. */
        final long[] cells;
        final BitSet approved = new BitSet(4096);
        boolean paletteChecked, simplePalette;

        Section(Key key, int kind, int baseX, int baseY, int baseZ, long[] cells) {
            this.key = key;
            this.kind = kind;
            this.baseX = baseX;
            this.baseY = baseY;
            this.baseZ = baseZ;
            this.cells = cells;
        }

        long cell(int bit) {
            return BlockPos.asLong(baseX + (bit & 15), baseY + ((bit >> 8) & 15), baseZ + ((bit >> 4) & 15));
        }

        double distanceSqr(Vec3 point) {
            double x = baseX + 8 - point.x;
            double y = baseY + 8 - point.y;
            double z = baseZ + 8 - point.z;
            return x * x + y * y + z * z;
        }
    }

    static final class Plan {
        final List<Section> sections;
        final Long2IntOpenHashMap cellSection;
        final int full, partial, skip;

        Plan(List<Section> sections, Long2IntOpenHashMap cellSection, int full, int partial, int skip) {
            this.sections = sections;
            this.cellSection = cellSection;
            this.full = full;
            this.partial = partial;
            this.skip = skip;
        }

        int candidates() {
            return cellSection.size();
        }

        int approved() {
            int count = 0;
            for (var section : sections) count += section.approved.cardinality();
            return count;
        }

        /** True when the cell was part of the blast plan but the detonate event removed it. */
        boolean rejected(BlockPos pos) {
            int index = cellSection.get(pos.asLong());
            return index >= 0 && !sections.get(index).approved.get(bit(pos));
        }
    }

    static Plan plan(ServerLevel level, BlastShape shape) {
        int minSX = Math.floorDiv(shape.minX(), 16), maxSX = Math.floorDiv(shape.maxX(), 16);
        int minSZ = Math.floorDiv(shape.minZ(), 16), maxSZ = Math.floorDiv(shape.maxZ(), 16);
        int minSY = Math.max(level.getMinBuildHeight() >> 4, Math.floorDiv(shape.shapeMinY(), 16));
        int maxSY = Math.min((level.getMaxBuildHeight() - 1) >> 4, Math.floorDiv(shape.shapeMaxY(), 16));
        var sections = new ArrayList<Section>();
        int full = 0, partial = 0, skip = 0;
        for (int sx = minSX; sx <= maxSX; sx++) for (int sz = minSZ; sz <= maxSZ; sz++) {
            if (!level.hasChunkAt(new BlockPos(sx << 4, level.getMinBuildHeight(), sz << 4))) continue;
            var chunk = level.getChunk(sx, sz);
            int baseX = sx << 4, baseZ = sz << 4;
            for (int sy = minSY; sy <= maxSY; sy++) {
                int kind = shape.sectionKind(sx, sy, sz);
                if (kind == BlastShape.SECTION_SKIP) {
                    skip++;
                    continue;
                }
                int baseY = sy << 4;
                var section = chunk.getSection(level.getSectionIndexFromSectionY(sy));
                if (section.hasOnlyAir()) continue;
                long[] cells = null;
                if (kind == BlastShape.SECTION_PARTIAL) {
                    var list = new LongArrayList();
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                        if (!shape.planContains(baseX + x + .5, baseY + y + .5, baseZ + z + .5)) continue;
                        list.add(BlockPos.asLong(baseX + x, baseY + y, baseZ + z));
                    }
                    if (list.isEmpty()) continue;
                    cells = list.toLongArray();
                    partial++;
                } else {
                    full++;
                }
                sections.add(new Section(new Key(sx, sy, sz), kind, baseX, baseY, baseZ, cells));
            }
        }
        sections.sort(Comparator.comparingDouble(section -> section.distanceSqr(shape.point)));
        var map = new Long2IntOpenHashMap();
        map.defaultReturnValue(-1);
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            if (section.cells == null) {
                for (int bit = 0; bit < 4096; bit++) map.put(section.cell(bit), i);
            } else {
                for (long key : section.cells) map.put(key, i);
            }
        }
        return new Plan(List.copyOf(sections), map, full, partial, skip);
    }
}
