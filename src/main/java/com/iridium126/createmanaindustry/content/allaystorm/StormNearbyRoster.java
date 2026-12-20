package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import net.minecraft.util.Mth;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Per-tick analytic home positions. Reservation changes are visible to every draw. */
final class StormNearbyRoster {
    private static final int CELL = 8;
    private final ArrayList<Bucket> buckets = new ArrayList<>();
    private final Long2IntOpenHashMap cells = new Long2IntOpenHashMap();
    private final BitSet chosen = new BitSet();
    private BitSet reserved, dead;
    private int indexed = -1;
    private AllayStormPhases anchor, phase;
    private Vec3 origin, center;
    private StormMemberReturns returns;
    private long now;
    private float radius;
    private double margin;
    private int used, initialized, seed;
    private int[] links = new int[0];
    private double[] positions = new double[0];
    private double[] fixed = new double[0];
    private float[] motion = new float[0];

    private static final class Bucket {
        int x, y, z, head;
        boolean current;
        double distance;
        double lowerBound(Vec3 point) {
            double dx = axis(point.x, x), dy = axis(point.y, y), dz = axis(point.z, z);
            return dx * dx + dy * dy + dz * dz;
        }
        private static double axis(double point, int key) {
            double start = key * (double) CELL;
            return Math.max(0, Math.max(start - point, point - (start + CELL)));
        }
    }
    private static final Comparator<Bucket> NEAREST = Comparator.comparingDouble(bucket -> bucket.distance);
    record Match(int[] members, double farthest) {
        static final Match EMPTY = new Match(new int[0], 0);
    }

    static Supplier<StormNearbyRoster> lazy(AllayStormData data, Vec3 center, long tick, BitSet reserved) {
        return lazy(data, center, tick, reserved, null, tick);
    }

    static Supplier<StormNearbyRoster> lazy(AllayStormData data, Vec3 center, long tick, BitSet reserved,
                                            StormMemberReturns returns, long now) {
        return new StormNearbyRoster().draw(data, center, tick, reserved, returns, now);
    }

    Supplier<StormNearbyRoster> draw(AllayStormData data, Vec3 center, long tick, BitSet reserved,
                                    StormMemberReturns returns, long now) {
        return new Supplier<>() {
            private StormNearbyRoster roster;
            @Override public StormNearbyRoster get() {
                if (roster == null) roster = refresh(data, center, tick, reserved, returns, now);
                return roster;
            }
        };
    }

    StormNearbyRoster(AllayStormData data, Vec3 center, long tick, BitSet reserved) {
        this(data, center, tick, reserved, null, tick);
    }

    StormNearbyRoster(AllayStormData data, Vec3 center, long tick, BitSet reserved,
                      StormMemberReturns returns, long now) {
        refresh(data, center, tick, reserved, returns, now);
    }

    StormNearbyRoster() {}

    // Index cells stay in the anchor frame. A translated query and a conservative
    // displacement bound allow exact, lazy updates of just the visited buckets.
    private double displacement() {
        double rotation = Math.abs(Math.IEEEremainder((double)phase.rotation() - anchor.rotation(), 2 * Math.PI));
        double conveyor = Math.abs((double)phase.conveyor() - anchor.conveyor());
        float scale = Math.max(Math.abs(phase.conveyor()), Math.abs(anchor.conveyor()));
        // rate/span <= .35/.9. Include rounding of both float products and sums.
        double flow = 6.284 * (.39 * conveyor + 4 * Math.ulp(scale + 2));
        // |dr/dflow| <= .526 R. The logarithmic spiral adds at most
        // pi/log(10) times |dr| tangentially. Vertical slope <= 3 + 3.6.
        return radius * (1.16 * rotation + 1.26 * flow) + 6.61 * flow + 1e-5;
    }

    private void update(int member) {
        locate(member, radius, phase, center, fixed, motion, positions);
        int i = member * 4;
        positions[i+3] = returns == null ? 0 : returns.penalty(member, now, positions[i], positions[i+1], positions[i+2]);
    }

    StormNearbyRoster refresh(AllayStormData data, Vec3 center, long tick, BitSet reserved,
                              StormMemberReturns returns, long now) {
        this.reserved = reserved;
        if (links.length < data.count) {
            int size = Integer.highestOneBit(Math.max(1, data.count - 1)) << 1;
            links = new int[size];
            positions = new double[size * 4];
            fixed = Arrays.copyOf(fixed, size * 4);
            motion = Arrays.copyOf(motion, size * 5);
        }
        if (seed != data.stormSeed) {
            seed = data.stormSeed;
            initialized = 0;
            indexed = -1;
        }
        for (; initialized < data.count; initialized++)
            cache(initialized, StormMemberHash.memberSeed(seed, initialized), fixed, motion);
        this.center = center;
        this.returns = returns;
        this.now = now;
        dead = data.dead;
        radius = AllayStormData.vortexRadius(data.count);
        phase = AllayStormPhases.evaluate(data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                data.phaseStartGameTime(), tick, data.count, data.stormSeed);
        if (indexed == data.count && (margin = displacement()) <= CELL / 2.0) {
            for (int i = 0; i < used; i++) buckets.get(i).current = false;
            return this;
        }
        anchor = phase;
        origin = center;
        indexed = data.count;
        margin = 0;
        cells.clear();
        used = 0;
        for (int member = 0; member < data.count; member++) {
            update(member);
            int offset = member * 4;
            double x = positions[offset], y = positions[offset+1], z = positions[offset+2];
            int cx = Mth.floor(x / CELL), cy = Mth.floor(y / CELL), cz = Mth.floor(z / CELL);
            long key = BlockPos.asLong(cx, cy, cz);
            int index = cells.get(key) - 1;
            if (index < 0) {
                index = used++;
                cells.put(key, used);
                if (index == buckets.size()) buckets.add(new Bucket());
                var bucket = buckets.get(index);
                bucket.x = cx;
                bucket.y = cy;
                bucket.z = cz;
                bucket.head = -1;
                bucket.current = true;
            }
            var bucket = buckets.get(index);
            links[member] = bucket.head;
            bucket.head = member;
        }
        return this;
    }

    Match match(Vec3[] slots, int seed) {
        chosen.clear();
        var roster = new int[slots.length];
        var visits = buckets.subList(0, used);
        double farthest = 0;
        Vec3 center=Vec3.ZERO;
        for(Vec3 slot:slots)center=center.add(slot);
        center=center.scale(1.0/slots.length);
        double extent=0;
        for(Vec3 slot:slots)extent=Math.max(extent,slot.distanceTo(center));
        Vec3 translation = origin.subtract(this.center);
        Vec3 query = center.add(translation);
        for (var bucket : visits) bucket.distance = bucket.lowerBound(query);
        visits.sort(NEAREST);
        int first = Math.floorMod(StormAttackMembers.mix(seed), slots.length);
        for (int step = 0; step < slots.length; step++) {
            int rank = (first + step) % slots.length;
            Vec3 point = slots[rank];
            Vec3 local = point.add(translation);
            int best = -1;
            double bestDistance = Double.POSITIVE_INFINITY;
            double stop = Double.POSITIVE_INFINITY;
            for (int j = 0; j < used; j++) {
                var visit = buckets.get(j);
                if (visit.distance > stop) break;
                double limit = bestDistance + margin;
                if (visit.lowerBound(local) > limit * limit) continue;
                if (!visit.current) {
                    for (int member = visit.head; member >= 0; member = links[member]) update(member);
                    visit.current = true;
                }
                for (int member = visit.head; member >= 0; member = links[member]) {
                    if (dead.get(member) || chosen.get(member) || reserved.get(member)) continue;
                    int offset = member * 4;
                    double dx = positions[offset] - point.x;
                    double dy = positions[offset+1] - point.y;
                    double dz = positions[offset+2] - point.z;
                    double candidate = Math.sqrt(dx*dx + dy*dy + dz*dz) + positions[offset+3];
                    if (candidate < bestDistance || candidate == bestDistance && member < best) {
                        best = member;
                        bestDistance = candidate;
                        double bound = bestDistance + extent + margin;
                        stop = bound * bound + 1e-9;
                    }
                }
            }
            if (best < 0) return Match.EMPTY;
            roster[rank] = best;
            chosen.set(best);
            farthest = Math.max(farthest, bestDistance);
        }
        return new Match(roster, farthest);
    }

    static float gatherSeconds(double farthest, double speedAdvantage) {
        return (float) (Math.ceil((farthest / speedAdvantage + 2) * 20) / 20);
    }

    private static float hash(float value) {
        return StormMemberHash.hash1(value);
    }

    static Vec3 home(AllayStormData data, int member, long tick, Vec3 center) {
        var phase = AllayStormPhases.evaluate(data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                data.phaseStartGameTime(), tick, data.count, data.stormSeed);
        return home(StormMemberHash.memberSeed(data.stormSeed, member), AllayStormData.vortexRadius(data.count),
                phase, center);
    }

    // Position half of cmiTyphoonHome, including the per-member vertical band and micro jitter.
    static Vec3 home(float member, float radius, AllayStormPhases phase, Vec3 center) {
        var motion = new float[5];
        var fixed = new double[4];
        cache(0, member, fixed, motion);
        locate(0, radius, phase, center, fixed, motion, fixed);
        return new Vec3(fixed[0], fixed[1], fixed[2]);
    }

    private static void cache(int id, float member, double[] fixed, float[] motion) {
        float arm = (float) Math.floor(hash(member * 5.7f) * 6) * 1.04719755f;
        float gaussianSeed = member * 9.1f;
        double jitter = Math.sqrt(-2 * Math.log(Math.max(hash(gaussianSeed), 1e-6f)))
                * Math.cos(6.2831853f * hash(gaussianSeed + 17.17f)) * .2094f;
        float rate = .15f + hash(member * 13.9f) * .2f;
        float fringe = hash(member * 23.1f);
        float span = .9f + .15f * fringe;
        float jitterSeed = member * 17.3f;
        double azimuth = hash(jitterSeed) * 6.2831853f;
        double jy = hash(jitterSeed + 3.1f) * 2 - 1;
        double jxy = Math.sqrt(Math.max(0, 1 - jy * jy));
        double magnitude = .4f * hash(member * 19.3f);
        int f = id * 4, m = id * 5;
        fixed[f] = arm + jitter;
        fixed[f+1] = Math.cos(azimuth) * jxy * magnitude;
        fixed[f+2] = jy * magnitude;
        fixed[f+3] = Math.sin(azimuth) * jxy * magnitude;
        motion[m] = hash(member * 11.3f);
        motion[m+1] = rate / span;
        motion[m+2] = span;
        motion[m+3] = fringe;
        motion[m+4] = hash(member * 29.3f) - .5f;
    }

    private static void locate(int id, float radius, AllayStormPhases phase, Vec3 center,
                               double[] fixed, float[] motion, double[] out) {
        int f = id * 4, m = id * 5;
        float span = motion[m+2], fringe = motion[m+3];
        float cycle = motion[m] + phase.conveyor() * motion[m+1];
        double flow = 6.2831853f * (cycle - Math.floor(cycle));
        double radialCycle = (1 - Math.cos(flow)) * .5;
        float eye = radius * .1f;
        double r = eye + radius * span * radialCycle;
        double funnel = Math.clamp(radius * .2f, 2, 6) * (1 - radialCycle);
        double y = -1.2f + (funnel + 1.2f) * (.5 + .5 * Math.sin(flow))
                + motion[m+4] * Math.clamp(radius * .4f, 3, 8);
        double theta = fixed[f] + phase.rotation() - Math.signum(phase.omega())
                * Math.PI / Math.log(radius * (1 + .15f * fringe) / eye) * Math.log(r / eye);
        double x = Math.cos(theta) * r + fixed[f+1];
        y += fixed[f+2];
        double z = Math.sin(theta) * r + fixed[f+3];
        out[f] = center.x + x;
        out[f+1] = center.y + y;
        out[f+2] = center.z + z;
    }
}
