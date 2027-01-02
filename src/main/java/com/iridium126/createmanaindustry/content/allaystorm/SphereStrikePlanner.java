package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import net.minecraft.core.BlockPos;

/** Incremental search over the required frontier. Optional walls can be hit,
 * but only avoided work in the lift path pays for another launch. */
final class SphereStrikePlanner {
    static final int MIN_GAIN = 160;
    record Target(BlockPos block, BlockPos hit, int gain) {}
    // A score sample represents eight cells. A round ties up 257 real blocks, its
    // crew and a rigid-body slot. Small, isolated yields are cheaper to beam.
    static boolean worthRound(int estimated, int peak) {
        return estimated >= Math.max(MIN_GAIN, peak / 80);
    }

    // Actual masked yield includes the effect of premature side contacts and
    // permission vetoes, neither of which can be inferred from a dry crater.
    static boolean productive(int removed, int peak) {
        return removed >= Math.max(64, peak / 160);
    }


    private final StormBlastCoverage field = StormBallistics.Crater.field();
    private final LongOpenHashSet sampled = new LongOpenHashSet();
    private final List<BlockPos> excluded;
    private final TrialChamberGeometry.Height outside;
    private int cursor;
    private final LongSet blockedColumns;
    private Target best;
    private final TrialChamberGeometry geometry;
    SphereStrikePlanner(TrialChamberGeometry geometry, List<BlockPos> excluded) {
        this(geometry, excluded, null);
    }
    SphereStrikePlanner(TrialChamberGeometry geometry, List<BlockPos> excluded, TrialChamberGeometry.Height outside) {
        this(geometry, excluded, outside, LongSet.of());
    }

    SphereStrikePlanner(TrialChamberGeometry geometry, List<BlockPos> excluded, TrialChamberGeometry.Height outside,
                        LongSet blockedColumns) {
        this.blockedColumns = blockedColumns;
        this.geometry = geometry;
        this.excluded = excluded;
        this.outside = outside;
    }

    // Consider a live frontier cell per 6x6x8 sector. Repeat the search after
    // each commit, so new crater bottoms compete with untouched surface rock.
    boolean advance(long deadline) {
        int probes = 0;
        while (cursor < geometry.order.size()) {
            if ((cursor & 63) == 0 && System.nanoTime() >= deadline) return false;
            var c = geometry.order.get(cursor++);
            if (c.rock.isEmpty() || blockedColumns.contains(BlockPos.asLong(c.x, 0, c.z))) continue;
            var p = c.top();
            long sector = BlockPos.asLong(Math.floorDiv(c.x, 6), p.getY() >> 3, Math.floorDiv(c.z, 6));
            if (p.getY() <= c.roof || sampled.contains(sector)) continue;
            boolean skip = false;
            for (var other : excluded) if (other.distSqr(p) < 24 * 24) { skip = true; break; }
            if (skip) continue;
            var hit = geometry.contact(p, outside);
            if (hit == null || !geometry.rock(hit)) continue;
            sampled.add(sector);
            int score = estimate(hit);
            if (best == null || score > best.gain) best = new Target(p, hit, score);
            if (++probes >= 32 || System.nanoTime() >= deadline) return false;
        }
        return true;
    }

    int estimate(BlockPos hit) {
        return 8 * field.score(hit, p -> {
            var c = geometry.at(p);
            if (c == null || c.optional || p.getY() < c.floor || !c.rock.get(p.getY() - c.floor)) return -1;
            return 6;
        }, Double.POSITIVE_INFINITY);
    }
    Target best() { return best; }
}
