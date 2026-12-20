package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Samples;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.IntPredicate;

/** Per-dimension, server-thread interaction snapshots and request budget. */
final class StormInteractionSamples {
    static final int EXACT = 0, PROJECTILE = 1, TRACKED = 2, WARM = 3;
    static final int MAX_AGE = 6;
    private static final int MAX_QUEUED = 256;
    private static final int MEMBER_BITS = 17;

    record Member(StormIdentity storm, int index) {
        UUID uuid() {
            var dimension = storm.dimension();
            long prefix = hash(dimension.getPath(), hash(dimension.getNamespace(), 0xcbf29ce484222325L) ^ ':');
            return new UUID((prefix & (-1L << MEMBER_BITS)) | index, storm.epoch());
        }

        private static long hash(String text, long hash) {
            for (int i = 0; i < text.length(); i++) hash = (hash ^ text.charAt(i)) * 0x100000001b3L;
            return hash;
        }

        static Member decode(StormIdentity storm, UUID uuid) {
            if (uuid.getLeastSignificantBits() != storm.epoch()) return null;
            var member = new Member(storm, (int) (uuid.getMostSignificantBits() & ((1 << MEMBER_BITS) - 1)));
            return member.uuid().equals(uuid) ? member : null;
        }
    }

    private record Entry(Sample sample, long tick, long sequence) {}
    private record Demand(UUID user, AABB bounds, int member, int priority) {}
    private record Batch(List<AABB> regions, List<Integer> members) {
        Batch() { this(new ArrayList<>(), new ArrayList<>()); }
        boolean add(Demand demand) {
            if (demand.bounds == null) {
                if (members.contains(demand.member)) return false;
                return members.add(demand.member);
            }
            // A higher priority region already samples this entire volume. Do not
            // enlarge it, which could dilute exact hits under a truncated response.
            var box = demand.bounds;
            for (var region : regions)
                if (region.minX <= box.minX && region.minY <= box.minY && region.minZ <= box.minZ
                        && region.maxX >= box.maxX && region.maxY >= box.maxY && region.maxZ >= box.maxZ)
                    return false;
            return regions.add(demand.bounds);
        }
    }
    private record Pending(Request request, long issuedAt, long motionRevision, AABB warm) {}

    private static final class Source {
        long lastWarm = Long.MIN_VALUE;
        long lastWarmResponse = Long.MIN_VALUE;
        Vec3 warmCenter;
        boolean sparse, crowded, narrow;

        AABB warmBounds(AABB requested, long now) {
            var center = requested.getCenter();
            boolean stationary = warmCenter != null && center.distanceToSqr(warmCenter) < 1;
            boolean fresh = lastWarmResponse != Long.MIN_VALUE && now - lastWarmResponse <= MAX_AGE;
            if (stationary && fresh && sparse && now - lastWarm < 4) return null;
            if (stationary && fresh && crowded && !narrow) return new AABB(center, center).inflate(8);
            return requested;
        }

        final Int2ObjectOpenHashMap<Entry> members = new Int2ObjectOpenHashMap<>();
        final Long2ObjectOpenHashMap<Int2ObjectOpenHashMap<Entry>> cells = new Long2ObjectOpenHashMap<>();
        final Long2ObjectOpenHashMap<Pending> pending = new Long2ObjectOpenHashMap<>();

        void put(Sample sample, long tick) {
            put(sample, tick, 0);
        }

        void put(Sample sample, long tick, long requestSequence) {
            var entry = new Entry(sample, tick, requestSequence);
            var old = members.put(sample.member(), entry);
            if (old != null) unlink(old);
            cells.computeIfAbsent(cell(sample.position()), ignored -> new Int2ObjectOpenHashMap<>())
                    .put(sample.member(), entry);
        }

        void remove(int member) {
            var entry = members.remove(member);
            if (entry != null) unlink(entry);
        }

        private void unlink(Entry entry) {
            long cell = cell(entry.sample.position());
            var entries = cells.get(cell);
            entries.remove(entry.sample.member());
            if (entries.isEmpty()) cells.remove(cell);
        }

        void expire(long now) {
            for (var it = members.values().iterator(); it.hasNext();) {
                var entry = it.next();
                if (now - entry.tick > MAX_AGE) {
                    unlink(entry);
                    it.remove();
                }
            }
            pending.values().removeIf(p -> now - p.issuedAt > MAX_AGE);
        }
    }

    private StormIdentity identity;
    private UUID authority;
    private long sequence, motionRevision, authorityCutoff;
    private long lastBatch = Long.MIN_VALUE;
    private final BitSet consuming = new BitSet();
    private final Map<UUID, Source> sources = new HashMap<>();
    private final LinkedHashSet<Demand> demands = new LinkedHashSet<>();
    private final Int2LongOpenHashMap memberRevisions = new Int2LongOpenHashMap();

    void reset(StormIdentity next) {
        if (java.util.Objects.equals(identity, next)) return;
        identity = next;
        sources.clear();
        demands.clear();
        memberRevisions.clear();
        consuming.clear();
        authority = null;
        lastBatch = Long.MIN_VALUE;
    }

    void active(Set<UUID> players, UUID nextAuthority) {
        sources.keySet().retainAll(players);
        for (var player : players) add(player);
        authority(nextAuthority);
    }

    void authority(UUID next) {
        if (authority != null && !authority.equals(next) && sources.containsKey(authority))
            sources.put(authority, new Source());
        if (!java.util.Objects.equals(authority, next)) authorityCutoff = sequence;
        authority = next;
    }

    void add(UUID source) {
        sources.computeIfAbsent(source, ignored -> new Source());
    }

    void remove(UUID source) {
        sources.remove(source);
        if (source.equals(authority)) authority = null;
    }

    private UUID source(UUID requested) {
        if (requested != null && sources.containsKey(requested)) return requested;
        return authority != null && sources.containsKey(authority) ? authority : null;
    }

    // Only the latest moving player region matters at dispatch. Exact and projectile demands stay independent.
    void warmPlayer(UUID user, AABB bounds) {
        if (!finite(bounds)) return;
        demands.removeIf(d -> d.priority == WARM && user.equals(d.user));
        demand(user, bounds, WARM);
    }

    void demand(UUID user, AABB bounds, int priority) {
        if (finite(bounds)) queue(new Demand(user, bounds, -1, priority));
    }

    void demand(UUID user, int member) {
        demand(user, member, EXACT);
    }

    void demand(UUID user, int member, int priority) {
        queue(new Demand(user, null, member, priority));
    }

    private void queue(Demand demand) {
        int priority = demand.priority;
        if (demands.size() >= MAX_QUEUED && priority != EXACT) return;
        if (demands.contains(demand)) return;
        if (demands.size() >= MAX_QUEUED) {
            Demand evict = null;
            for (var queued : demands) if (queued.priority > priority) { evict = queued; break; }
            if (evict == null) return;
            demands.remove(evict);
        }
        demands.add(demand);
    }

    boolean due(long now) {
        return identity != null && (lastBatch == Long.MIN_VALUE || now - lastBatch >= 2);
    }

    void dispatch(long now, BiConsumer<UUID, Request> send) {
        if (!due(now)) return;
        lastBatch = now;
        sources.values().forEach(s -> s.expire(now));
        var groups = new java.util.LinkedHashMap<UUID, Batch>();
        int count = 0;
        var warm = new HashMap<UUID, AABB>();
        var ordered = demands.stream().sorted(Comparator.comparingInt(Demand::priority)
                .thenComparingLong(d -> d.priority == WARM && sources.containsKey(d.user)
                        ? sources.get(d.user).lastWarm : Long.MIN_VALUE)).toList();
        for (var demand : ordered) {
            if (count >= StormInteractionPackets.MAX_REGIONS) break;
            UUID id = demand.priority == WARM ? demand.user : source(demand.user);
            if (id == null || !sources.containsKey(id)) continue;
            demands.remove(demand);
            if (demand.priority == WARM) {
                var src = sources.get(id);
                var bounds = src.warmBounds(demand.bounds, now);
                if (bounds == null || warm.containsKey(id)) continue;
                var batch = groups.computeIfAbsent(id, ignored -> new Batch());
                if (!batch.add(new Demand(id, bounds, -1, WARM))) continue;
                warm.put(id, bounds);
                src.lastWarm = now;
                src.warmCenter = bounds.getCenter();
                src.narrow = bounds != demand.bounds;
                count++;
            } else if (groups.computeIfAbsent(id, ignored -> new Batch()).add(demand)) count++;
        }
        demands.removeIf(demand -> demand.priority == WARM || demand.priority == PROJECTILE);
        if (count == 0) return;
        int perRegion = StormInteractionPackets.MAX_RECORDS / count;
        for (var group : groups.entrySet()) {
            var batch = group.getValue();
            var area = warm.get(group.getKey());
            boolean warmOnly = area != null && batch.regions.size() == 1 && batch.members.isEmpty();
            int budget = warmOnly ? Math.min(128, perRegion) : perRegion;
            var request = new Request(identity, ++sequence, budget, List.copyOf(batch.regions), List.copyOf(batch.members));
            sources.get(group.getKey()).pending.put(request.sequence(), new Pending(request, now, motionRevision,
                    warmOnly ? area : null));
            send.accept(group.getKey(), request);
        }
    }

    void accept(UUID id, Samples response, long now, IntPredicate alive) {
        var source = sources.get(id);
        if (source == null || !response.storm().equals(identity)) return;
        var pending = source.pending.remove(response.sequence());
        if (pending == null || now - pending.issuedAt > MAX_AGE || response.tick() > now
                || response.tick() < now - MAX_AGE
                || response.records().size() > pending.request.limit()) return;
        int complete = response.completeRegions() & ((1 << pending.request.regions().size()) - 1);
        long revision = Math.min(pending.motionRevision, response.motionRevision());
        var seen = new IntOpenHashSet();
        for (var sample : response.records()) {
            if (!alive.test(sample.member()) || !finite(sample.position()) || !finite(sample.velocity())
                    || sample.velocity().lengthSqr() > 256 * 256
                    || !pending.request.members().contains(sample.member())
                        && pending.request.regions().stream().noneMatch(box -> box.contains(sample.position()))) continue;
            if (memberRevisions.get(sample.member()) > revision || !seen.add(sample.member())) continue;
            var existing = source.members.get(sample.member());
            if (existing == null || existing.tick <= response.tick()) source.put(sample, response.tick(), response.sequence());
        }
        // Only a complete, wide, standalone warm response can justify reducing the cadence.
        if (pending.warm != null && pending.issuedAt == source.lastWarm && !source.narrow) {
            source.lastWarmResponse = response.tick();
            source.sparse = complete == 1 && seen.size() <= 8;
            source.crowded = complete == 0;
        }
        if (complete == 0) return;
        for (var it = source.members.values().iterator(); it.hasNext();) {
            var entry = it.next();
            int member = entry.sample.member();
            if (entry.tick > response.tick() || seen.contains(member) || memberRevisions.get(member) > revision) continue;
            for (int i = complete; i != 0; i &= i - 1) {
                if (pending.request.regions().get(Integer.numberOfTrailingZeros(i)).contains(entry.sample.position())) {
                    source.unlink(entry);
                    it.remove();
                    break;
                }
            }
        }
    }

    record VisualSeed(long tick, List<Sample> samples) {}

    /** Only reuse validated responses to requests issued during this authority tenure.
     * Server motion overrides have sequence zero and cannot masquerade as captured frames. */
    VisualSeed visualSeed(StormIdentity expected, UUID sender, Vec3 eye, long now) {
        if (sender == null || !sender.equals(authority) || !expected.equals(identity)) return null;
        var source = sources.get(sender);
        if (source == null) return null;
        long newest = Long.MIN_VALUE;
        var samples = new ArrayList<Sample>();
        for (var entry : source.members.values()) {
            if (entry.sequence <= authorityCutoff || entry.tick < newest || entry.tick > now
                    || now - entry.tick > MAX_AGE || eye.distanceToSqr(entry.sample.position()) > 32 * 32) continue;
            if (entry.tick > newest) {
                samples.clear();
                newest = entry.tick;
            }
            samples.add(entry.sample);
        }
        if (samples.isEmpty()) return null;
        samples.sort(Comparator.comparingDouble((Sample row) -> eye.distanceToSqr(row.position()))
                .thenComparingInt(Sample::member));
        return new VisualSeed(newest, samples);
    }

    Sample get(UUID user, int index, long now) {
        var source = sources.get(source(user));
        if (source == null) return null;
        var entry = source.members.get(index);
        return entry != null && now - entry.tick <= MAX_AGE ? entry.sample : null;
    }

    List<Sample> query(UUID user, AABB bounds, long now) {
        var source = sources.get(source(user));
        if (source == null || source.cells.isEmpty() || !finite(bounds)) return List.of();
        var result = new ArrayList<Sample>();
        int x0 = section(bounds.minX), x1 = section(bounds.maxX);
        int y0 = section(bounds.minY), y1 = section(bounds.maxY);
        int z0 = section(bounds.minZ), z1 = section(bounds.maxZ);
        long nx = (long) x1 - x0 + 1, ny = (long) y1 - y0 + 1, nz = (long) z1 - z0 + 1;
        int cells = source.cells.size();
        if (nx > cells || ny > cells || nz > cells || nx * ny > cells || nx * ny * nz > cells) {
            for (var entry : source.members.values()) collect(entry, bounds, now, result);
        } else {
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) {
                var entries = source.cells.get(SectionPos.asLong(x, y, z));
                if (entries != null) for (var entry : entries.values()) collect(entry, bounds, now, result);
            }
        }
        result.sort(Comparator.comparingInt(Sample::member));
        return result;
    }

    long override(Sample sample, long now, boolean teleport) {
        long revision = ++motionRevision;
        memberRevisions.put(sample.member(), revision);
        for (var source : sources.values()) {
            if (teleport) source.put(sample, now);
            else {
                var previous = source.members.get(sample.member());
                if (previous != null && now - previous.tick <= MAX_AGE)
                    source.put(new Sample(sample.member(), previous.sample.position(), sample.velocity()), previous.tick);
            }
        }
        return revision;
    }

    boolean beginConsumption(int member) {
        if (consuming.get(member)) return false;
        consuming.set(member);
        return true;
    }

    void endConsumption(int member) { consuming.clear(member); }

    void death(int member) {
        for (var source : sources.values()) source.remove(member);
        memberRevisions.remove(member);
        demands.removeIf(demand -> demand.member == member);
    }

    long deactivate(int member) {
        for (var source : sources.values()) source.remove(member);
        long revision = ++motionRevision;
        memberRevisions.put(member, revision);
        demands.removeIf(demand -> demand.member == member);
        return revision;
    }

    private static void collect(Entry entry, AABB bounds, long now, List<Sample> out) {
        if (now - entry.tick <= MAX_AGE && bounds.contains(entry.sample.position())) out.add(entry.sample);
    }

    private static int section(double value) { return SectionPos.blockToSectionCoord(value); }

    private static long cell(Vec3 p) { return SectionPos.asLong(section(p.x), section(p.y), section(p.z)); }

    static boolean finite(Vec3 vec) {
        return Double.isFinite(vec.x) && Double.isFinite(vec.y) && Double.isFinite(vec.z);
    }

    private static boolean finite(AABB bounds) {
        return finite(new Vec3(bounds.minX, bounds.minY, bounds.minZ)) && finite(new Vec3(bounds.maxX, bounds.maxY, bounds.maxZ));
    }
}
