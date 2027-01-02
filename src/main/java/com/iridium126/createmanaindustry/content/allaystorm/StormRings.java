package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket.Frame;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import static com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry.*;

final class StormRings {
    private static final int[] NO_ROSTER = new int[0];
    private static final int SEARCH_SLICE = 32, ATTACK_SEARCHES_PER_TICK = 8;
    private static final java.util.concurrent.Executor WORKERS = Executors.newFixedThreadPool(2,
            Thread.ofPlatform().daemon().name("cmi-storm-drill-", 0).factory());
    private final Ring[] rings = new Ring[CAPACITY];
    StormWarehouse inventory;
    boolean collecting;
    private int ringCursor;
    private long blastRevision;
    private long terrainRevision, stationRevision;
    private double orbitAngle;
    private final LinkedHashMap<Integer, DrillQueue> drills = new LinkedHashMap<>();
    private final it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap edits = new it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap();
    final StormAttackStats stats = new StormAttackStats();

    private static final class DrillQueue {
        final LinkedHashMap<BlockPos, StormRingDrill> pending = new LinkedHashMap<>();
        final HashMap<BlockPos, DrillTarget> targets = new HashMap<>();
        DrillWork work;
        DrillWork failed;
    }

    private record DrillTarget(StormRingDrill drill, Vec3 point, List<StormRingDrill.Approach> stations) {
        DrillTarget plan() { return stations == null ? new DrillTarget(drill, point, drill.stations(point)) : this; }
    }
    private record DrillPlan(StormRingDrill drill, StormRingDrill.Approach approach, List<Vec3> route) {}
    private record DrillBatch(List<DrillTarget> targets, DrillPlan plan) {}
    private record DrillWork(Vec3 storm, Vec3 center, boolean observed, long terrain, long stations, int count,
                             StormRingNavigation.Terrain snapshot, CompletableFuture<DrillBatch> task) {}

    private static final class Ring {
        final int slot, id;
        final int[] roster;
        final UUID target;
        final StormRingDrill drill;
        final StormRingDrill.Approach approach;
        final long start, assemble;
        final Vec3 origin;
        final BitSet released = new BitSet(MEMBERS);
        int phase = GATHER;
        long entered, ready = Long.MIN_VALUE;
        Vec3 center, axis, right, velocity = Vec3.ZERO;
        Vec3 goal, goalTarget;
        List<Vec3> route = List.of();
        int waypoint;
        long retry, logicalFire;
        boolean logical;
        StormRingNavigation.Search search;
        StormRingBeam beam;
        boolean submitted, ended;
        StormBlast.Result drillResult;
        StormDrillLoot loot;

        Ring(int slot, int id, int[] roster, UUID target, long start, long assemble,
             Vec3 center, Vec3 axis, Vec3 right, StormRingDrill drill, StormRingDrill.Approach approach) {
            this.slot = slot;
            this.id = id;
            this.roster = roster;
            this.target = target;
            this.start = start;
            this.assemble = assemble;
            this.center = center;
            this.origin = center;
            this.axis = axis;
            this.right = right;
            this.drill = drill;
            this.approach = approach;
            entered = start;
        }
        Frame frame(boolean includeRoster) {
            return new Frame(slot, id, phase, drill != null, start, center, axis, right, velocity,
                    includeRoster ? roster : NO_ROSTER, beam == null ? null : beam.shot);
        }
        void phase(int next, long tick) {
            phase = next;
            entered = tick;
            ready = Long.MIN_VALUE;
        }
        int alive() { return MEMBERS - released.cardinality(); }
        boolean ready(long now) { return ready >= entered && now - ready <= 20; }
    }

    void clear() {
        for (var ring : rings) if (ring != null && ring.loot != null) ring.loot.cancel();
        java.util.Arrays.fill(rings, null);
        for (DrillQueue queue : drills.values()) if (queue.work != null) queue.work.task.cancel(false);
        drills.clear();
        edits.clear();
        terrainRevision = stationRevision = 0;
        blastRevision = 0;
        orbitAngle = 0;
    }

    ClientboundStormRingPacket snapshot(StormIdentity identity, long tick) {
        var frames = new ArrayList<Frame>();
        for (Ring ring : rings) if (ring != null && !ring.logical) frames.add(ring.frame(true));
        return frames.isEmpty() ? null : new ClientboundStormRingPacket(identity, tick, List.copyOf(frames));
    }

    int active() {
        int count = 0;
        for (Ring ring : rings) if (ring != null) count++;
        return count;
    }

    int activeDrills() {
        int count = 0;
        for (Ring ring : rings) if (ring != null && ring.drill != null) count++;
        return count;
    }

    int drillCapacity() {
        int active = activeDrills();
        return Math.max(0, Math.min(CAPACITY - PLAYER_SLOTS - active, CAPACITY - active()));
    }

    void drill(StormRingDrill drill) {
        drills.computeIfAbsent(drill.shaft(), unused -> new DrillQueue()).pending.putIfAbsent(drill.block(), drill);
    }

    void navigationChanged(BlockPos pos) {
        if (drills.isEmpty()) return;
        edits.putAndMoveToLast(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4), ++terrainRevision);
        if (edits.size() > 4096) edits.removeFirstLong();
    }

    void ready(long sample, int phase, int[] ids) {
        if (phase != HOLDING) return;
        for (int id : ids) for (Ring ring : rings) {
            if (ring != null && !ring.logical && ring.id == id && ring.phase == phase
                    && sample >= ring.entered && sample > ring.ready) ring.ready = sample;
        }
    }

    void dead(int member, StormMemberRegistry reserved) {
        for (Ring ring : rings) if (ring != null) {
            for (int rank = 0; rank < MEMBERS; rank++) {
                if (ring.roster[rank] == member && !ring.released.get(rank)) {
                    ring.released.set(rank);
                    reserved.release(ring.id, member);
                    return;
                }
            }
        }
    }

    void tick(ServerLevel level, AllayStormData data, Vec3 stormCenter, List<ServerPlayer> observers,
              List<ServerPlayer> due, StormMemberRegistry reserved, StormMemberReturns.Release released,
              Supplier<StormNearbyRoster> nearby, IntSupplier ids,
              Consumer<ClientboundStormRingPacket> send) {
        long now = level.getGameTime();
        var identity = StormIdentity.of(level, data);
        var changed = new Frame[CAPACITY];
        var observerById = new HashMap<UUID, ServerPlayer>();
        for (ServerPlayer player : observers) observerById.put(player.getUUID(), player);
        var terrain = new StormRingNavigation.Terrain(level);
        int attacksSearched = 0, first = Math.floorMod(ringCursor++, CAPACITY);
        for (int offset = 0; offset < CAPACITY; offset++) {
            Ring ring = rings[(first + offset) % CAPACITY];
            if (ring == null) continue;
            ServerPlayer target = observerById.get(ring.target);
            boolean targetValid = ring.drill != null ? ring.drill.valid().getAsBoolean() && (!ring.drill.projected() || ring.drill.mask().test(ring.drill.block()))
                    : target != null && target.isAlive() && !target.isSpectator();
            boolean observed = ring.drill == null || observed(observers, ring.drill.mouth(), stormCenter);
            boolean handoff = ring.logical && observed && ring.phase != FIRING && targetValid;
            if (!handoff && !observed && !ring.logical && ring.phase != FIRING) {
                ring.logical = true;
                ring.logicalFire = now + logicalFlightTicks(ring.origin, ring.approach.stop());
                changed[ring.slot] = endFrame(ring);
            }
            var oldPhase = ring.phase;
            boolean searchAllowed = ring.search != null && attacksSearched < ATTACK_SEARCHES_PER_TICK;
            if (searchAllowed) attacksSearched++;
            boolean keep = !handoff && (ring.phase == FIRING
                    ? ring.beam.advance(level, now, hit -> blast(level, ring, hit))
                    : targetValid && ring.alive() >= READY_MEMBERS
                        && advanceRing(level, terrain, ring, target, now, searchAllowed));
            if (!keep) {
                ring.ended = true;
                if (handoff) drill(ring.drill);
                else if (ring.drill != null && (!ring.submitted || ring.drillResult != null))
                    ring.drill.completion().accept(ring.drillResult);
                reserved.releaseUnfinished(ring.id, ring.roster, ring.released);
                if (ring.loot != null) ring.loot.release(ring.roster,ring.released,ring.center,released);
                else for (int rank = 0; !ring.logical && rank < MEMBERS; rank++) if (!ring.released.get(rank))
                    released.accept(ring.roster[rank], ring.center, 2);
                rings[ring.slot] = null;
                if (ring.drill != null) stationRevision++;
                if (!ring.logical) changed[ring.slot] = endFrame(ring);
            } else if (!ring.logical && (ring.phase != oldPhase
                    || (ring.phase == APPROACH || ring.phase == HOLDING) && (now & 1) == 0)) {
                changed[ring.slot] = ring.frame(false);
            }
        }
        if (!due.isEmpty()) schedule(level, data, stormCenter, due, reserved, nearby, ids, now, changed);
        scheduleDrills(level, terrain, data, stormCenter, observers, reserved, nearby, ids, now, changed);
        var frames = new ArrayList<Frame>();
        for (Frame frame : changed) if (frame != null) frames.add(frame);
        if (!frames.isEmpty()) send.accept(new ClientboundStormRingPacket(identity, now, List.copyOf(frames)));
    }

    private static Frame endFrame(Ring ring) {
        return new Frame(ring.slot, ring.id, END, ring.drill != null, 0, Vec3.ZERO, Vec3.ZERO,
                Vec3.ZERO, Vec3.ZERO, NO_ROSTER, null, ring.drill == null ? null
                : new StormFormationPackets.Shaft(ring.drill.mouth(), (float) ring.drill.radius()));
    }

    static long logicalFlightTicks(Vec3 from, Vec3 stop) {
        return (long) Math.ceil(from.distanceTo(stop) * (30.0 / StormMotion.CRUISE));
    }

    static boolean observed(List<ServerPlayer> observers, Vec3 site, Vec3 storm) {
        double range = AllayStormManager.ACTIVATE_RANGE;
        for (ServerPlayer player : observers)
            if (player.distanceToSqr(site) < range * range || player.distanceToSqr(storm) < range * range) return true;
        return false;
    }

    private void blast(ServerLevel level, Ring ring, BlockHitResult hit) {
        ring.submitted = true;
        StormRingDrill drill = ring.drill;
        if (!ring.logical && collecting && inventory != null)
            ring.loot = new StormDrillLoot(level, inventory, ring.roster.length,() -> collecting);
        StormBlast.enqueueBeam(level, hit, drill == null ? unused -> true
                : pos -> drill.valid().getAsBoolean() && drill.mask().test(pos), drill != null, ring.loot,
                drill != null && drill.projected(), result -> {
            if (ring.loot != null) ring.loot.complete(result.accepted());
            if (drill != null) {
                ring.drillResult = result;
                if (ring.ended) drill.completion().accept(result);
            }
        });
    }

    private void scheduleDrills(ServerLevel level, StormRingNavigation.Terrain live, AllayStormData data, Vec3 stormCenter,
                                List<ServerPlayer> observers, StormMemberRegistry reserved, Supplier<StormNearbyRoster> nearby,
                                IntSupplier ids, long now, Frame[] changed) {
        if (drills.isEmpty()) return;
        int available = StormAttackMembers.available(data.count, data.dead, reserved.mask());
        int activeDrills = activeDrills();
        for (var iterator = drills.values().iterator(); iterator.hasNext();) {
            DrillQueue queue = iterator.next();
            queue.pending.values().removeIf(drill -> {
                if (drill.valid().getAsBoolean()) return false;
                drill.completion().accept(null);
                queue.targets.remove(drill.block());
                return true;
            });
            if (queue.pending.isEmpty()) {
                if (queue.work != null) queue.work.task.cancel(false);
                iterator.remove();
                continue;
            }
            int slot = available >= MEMBERS && activeDrills < CAPACITY - PLAYER_SLOTS ? openSlot(changed) : CAPACITY;
            if (slot == CAPACITY) continue;
            StormRingDrill first = queue.pending.firstEntry().getValue();
            var occupied = new ArrayList<Vec3>();
            for (Ring ring : rings) if (ring != null && ring.drill != null && ring.drill.shaft() == first.shaft())
                occupied.add(ring.approach.stop());
            if (occupied.size() >= first.capacity()) continue;
            boolean observed = observed(observers, first.mouth(), stormCenter);
            // A logical ring has no approach path. Check the common vertical shot
            // against live terrain before paying for a snapshot and a worker job.
            if (!observed && first.projected() && queue.work == null) {
                var point = first.target(level);
                if (point != null) {
                    var stop = point.add(0, 44, 0);
                    if (stationAvailable(first, stop) && first.visible(live, stop, point)) {
                        var center = nextCenter(data, stormCenter, unused -> true);
                        var station = new StormRingDrill.Approach(point, stop, 44);
                        if (center != null && assemble(level, data, slot, center, point, null, first, station,
                                reserved, nearby, ids, now, changed, List.of(), true)) {
                            queue.pending.remove(first.block());
                            queue.targets.remove(first.block());
                            first.dispatched();
                            queue.failed = null;
                            available -= MEMBERS;
                            activeDrills++;
                            continue;
                        }
                    }
                }
            }
            if (queue.work != null) {
                DrillWork work = queue.work;
                if (!work.task.isDone()) continue;
                queue.work = null;
                if (work.task.isCompletedExceptionally()) {
                    queue.failed = work;
                    continue;
                }
                DrillBatch batch = work.task.join();
                for (DrillTarget item : batch.targets)
                    if (queue.pending.get(item.drill.block()) == item.drill) queue.targets.put(item.drill.block(), item);
                if (work.observed != observed || !work.snapshot.current(level, edits, work.terrain)) continue;
                DrillPlan plan = batch.plan;
                if (plan == null) {
                    if (first.projected()) {
                        // This batch is spatially bounded. An inaccessible corner
                        // must not prevent another wing from getting a station.
                        for (var item : batch.targets) {
                            var drill = item.drill;
                            if (!queue.pending.remove(drill.block(), drill)) continue;
                            queue.targets.remove(drill.block());
                            drill.completion().accept(null);
                        }
                    } else queue.failed = work;
                    continue;
                }
                Vec3 center = work.center.add(stormCenter.subtract(work.storm));
                if (queue.pending.get(plan.drill.block()) != plan.drill || !stationAvailable(plan.drill, plan.approach.stop())
                        || !assemblyAvailable(center)) continue;
                if (observed && !center.equals(work.center)
                        && (!plan.drill.insideShaft(center, plan.route.getFirst())
                            || !StormRingNavigation.clear(live, center, plan.route.getFirst()))) continue;
                if (assemble(level, data, slot, center, plan.approach.target(), null, plan.drill, plan.approach,
                        reserved, nearby, ids, now, changed, plan.route, !observed)) {
                    queue.pending.remove(plan.drill.block());
                    queue.targets.remove(plan.drill.block());
                    plan.drill.dispatched();
                    queue.failed = null;
                    available -= MEMBERS;
                    activeDrills++;
                }
                continue;
            }
            DrillWork failed = queue.failed;
            if (failed != null && failed.count == queue.pending.size() && failed.observed == observed
                    && failed.stations == stationRevision && sameGrid(failed.storm, stormCenter)
                    && failed.snapshot.current(level, edits, failed.terrain)) continue;
            Vec3 center = nextCenter(data, stormCenter, candidate -> !observed || StormRingNavigation.clear(live, candidate, candidate));
            if (center == null) continue;
            var candidates = new ArrayList<DrillTarget>();
            var bounds = new AABB(first.mouth(), first.entry()).inflate(first.projected() ? 4 : first.radius() + BEAM_RANGE);
            for (var entries = queue.pending.values().iterator(); entries.hasNext();) {
                StormRingDrill drill = entries.next();
                if (first.projected() && first.block().distSqr(drill.block()) > 16 * 16) continue;
                Vec3 point = drill.target(level);
                if (point == null) {
                    if (!live.loaded(ChunkPos.asLong(drill.block().getX() >> 4, drill.block().getZ() >> 4))) continue;
                    drill.completion().accept(new StormBlast.Result(true, List.of()));
                    entries.remove();
                    queue.targets.remove(drill.block());
                    continue;
                }
                DrillTarget cached = queue.targets.get(drill.block());
                candidates.add(cached != null && cached.point.equals(point) && cached.drill == drill
                        ? cached : new DrillTarget(drill, point, null));
                bounds = bounds.minmax(first.projected()
                        ? new AABB(point, point.add(0, BEAM_RANGE, 0)).inflate(26, 4, 26)
                        : new AABB(point, point).inflate(BEAM_RANGE + 1));
            }
            if (candidates.isEmpty()) continue;
            candidates.sort(Comparator.comparingInt(item -> item.drill.priority()));
            if (observed) bounds = bounds.minmax(new AABB(center, first.entry()).inflate(StormRingNavigation.DRILL_MARGIN + 4));
            var snapshot = new StormRingNavigation.Terrain(level, bounds);
            var task = CompletableFuture.supplyAsync(() -> planDrill(snapshot, center, observed, candidates, occupied), WORKERS);
            queue.work = new DrillWork(stormCenter, center, observed, terrainRevision, stationRevision,
                    queue.pending.size(), snapshot, task);
        }
    }

    private static boolean sameGrid(Vec3 a, Vec3 b) {
        return BlockPos.containing(a.scale(.5)).equals(BlockPos.containing(b.scale(.5)));
    }

    private static DrillBatch planDrill(StormRingNavigation.Terrain terrain, Vec3 center, boolean observed,
                                        List<DrillTarget> candidates, List<Vec3> occupied) {
        List<DrillTarget> planned = candidates.stream().map(DrillTarget::plan).toList();
        DrillPlan indirect = null;
        DrillPlan direct = null;
        for (DrillTarget item : planned) {
            DrillPlan fallback = null;
            for (var station : item.stations) {
                if (occupied.stream().anyMatch(p -> p.distanceToSqr(station.stop())
                        < StormRingDrill.STATION_GAP_SQUARED)) continue;
                StormRingDrill drill = item.drill;
                if (!drill.visible(terrain, station.stop(), item.point)) continue;
                if (!observed) return new DrillBatch(planned, new DrillPlan(drill, station, List.of()));
                if (!StormRingNavigation.clear(terrain, station.stop(), station.stop())) continue;
                if (drill.insideShaft(center, station.stop()) && StormRingNavigation.clear(terrain, center, station.stop())) {
                    direct = new DrillPlan(drill, station, List.of(station.stop()));
                    break;
                }
                if (indirect == null && fallback == null && ((!drill.projected() && drill.insideClearedColumn(station.stop()))
                        || (drill.projected() || station.stop().y >= drill.mouth().y)
                        && StormRingNavigation.clear(terrain, drill.entry(), station.stop())))
                    fallback = new DrillPlan(drill, station, List.of());
            }
            if (direct != null) break;
            if (indirect == null) indirect = fallback;
        }
        if (indirect == null) return new DrillBatch(planned, direct);
        Vec3 entry = indirect.drill.entry();
        var path = new ArrayList<Vec3>();
        if (StormRingNavigation.clear(terrain, center, entry)) {
            path.add(entry);
        } else {
            var search = new StormRingNavigation.Search(center, entry, StormRingNavigation.DRILL_MARGIN);
            search.advance(terrain, 2048);
            if (search.route().isEmpty()) return new DrillBatch(planned, direct);
            path.addAll(search.route());
        }
        path.add(indirect.approach.stop());
        return new DrillBatch(planned, new DrillPlan(indirect.drill, indirect.approach, List.copyOf(path)));
    }

    private void schedule(ServerLevel level, AllayStormData data, Vec3 stormCenter, List<ServerPlayer> due,
                          StormMemberRegistry reserved, Supplier<StormNearbyRoster> nearby, IntSupplier ids, long now, Frame[] changed) {
        int available = -1;
        int active = 0;
        for (Ring ring : rings) if (ring != null && ring.drill == null) active++;
        for (var player : due) {
            if (active >= ServerConfig.stormRingMaxActive) {
                stats.count(StormAttackStats.Reason.CAPACITY);
                break;
            }
            if (available < 0) available = StormAttackMembers.available(data.count, data.dead, reserved.mask());
            if (available < MEMBERS) {
                stats.count(data.aliveCount() < MEMBERS ? StormAttackStats.Reason.TOO_FEW : StormAttackStats.Reason.RESERVED);
                break;
            }
            int slot = openSlot(changed);
            if (slot == CAPACITY) break;
            Vec3 target = player.getBoundingBox().getCenter();
            var terrain = new StormRingNavigation.Terrain(level);
            Vec3 center = nextCenter(data, stormCenter, candidate -> StormRingNavigation.clear(terrain, candidate, candidate));
            if (center == null || !assemble(level, data, slot, center, target, player.getUUID(), null, null,
                    reserved, nearby, ids, now, changed, List.of(), false)) continue;
            active++;
            available -= MEMBERS;
            stats.count(StormAttackStats.Reason.LAUNCHED);
        }
    }

    private int openSlot(Frame[] changed) {
        int slot = 0;
        while (slot < CAPACITY && (rings[slot] != null || changed[slot] != null)) slot++;
        return slot;
    }

    private boolean stationAvailable(StormRingDrill drill, Vec3 stop) {
        for (Ring ring : rings) {
            if (ring != null && ring.drill != null && ring.drill.shaft() == drill.shaft()
                    && ring.approach.stop().distanceToSqr(stop) < StormRingDrill.STATION_GAP_SQUARED) return false;
        }
        return true;
    }

    private boolean assemble(ServerLevel level, AllayStormData data, int slot, Vec3 center, Vec3 target, UUID player,
                             StormRingDrill drill, StormRingDrill.Approach approach, StormMemberRegistry reserved,
                             Supplier<StormNearbyRoster> nearby, IntSupplier ids, long now, Frame[] changed,
                             List<Vec3> route, boolean logical) {
        Vec3 delta = target.subtract(approach == null ? center : approach.stop());
        Vec3 axis = delta.lengthSqr() < 1e-6 ? new Vec3(0, 1, 0) : delta.normalize();
        Vec3 right = StormRingGeometry.right(axis, Vec3.ZERO);
        int seed = level.random.nextInt();
        int[] roster;
        double farthest = 0;
        if (logical) {
            roster = StormAttackMembers.selectExact(data.count, data.dead, reserved.mask(), MEMBERS, seed);
        } else {
            var slots = new Vec3[MEMBERS];
            for (int rank = 0; rank < MEMBERS; rank++) slots[rank] = center.add(offset(axis, right, rank, 0));
            var selection = nearby.get().match(slots, seed);
            roster = selection.members();
            farthest = selection.farthest();
        }
        if (roster.length != MEMBERS) return false;
        long start = now + 4;
        long assembled = start + Math.round(20 * StormNearbyRoster.gatherSeconds(
                farthest, StormMotion.INTERCEPT - RADIUS * SPIN));
        var ring = new Ring(slot, ids.getAsInt(), roster, player, start, assembled,
                center, axis, right, drill, approach);
        ring.route = route;
        ring.logical = logical;
        if (logical) ring.logicalFire = now + logicalFlightTicks(center, approach.stop());
        rings[slot] = ring;
        reserved.reserve(ring.id, ring.roster);
        if (!logical) changed[slot] = ring.frame(true);
        return true;
    }

    private boolean assemblyAvailable(Vec3 center) {
        for (Ring ring : rings) if (ring != null && StormRingOrbit.overlaps(ring.center, center)) return false;
        return true;
    }

    private Vec3 nextCenter(AllayStormData data, Vec3 stormCenter, Predicate<Vec3> fits) {
        double orbit = StormRingOrbit.radius(data.count);
        double step = StormRingOrbit.step(orbit);
        int direction = StormRingOrbit.direction(data.stormSeed);
        int attempts = Math.max(1, (int) Math.ceil(Math.PI * 2 / step));
        for (int tier = 0; tier < StormRingOrbit.MAX_TIERS; tier++) {
            for (int attempt = 0; attempt < attempts; attempt++) {
                double angle = orbitAngle;
                orbitAngle = StormRingOrbit.wrap(orbitAngle + direction * step);
                Vec3 center = StormRingOrbit.center(stormCenter, orbit, angle, tier);
                if (assemblyAvailable(center) && fits.test(center)) return center;
            }
        }
        return null;
    }

    private boolean advanceRing(ServerLevel level, StormRingNavigation.Terrain terrain, Ring ring,
                                ServerPlayer player, long now, boolean searchAllowed) {
        if (now - ring.start >= MAX_AGE) return false;
        if (ring.logical) {
            if (now >= ring.logicalFire) {
                ring.center = ring.approach.stop();
                fire(level, ring, now);
            } else if (ring.drill.projected()) {
                // Logical rings used to occupy their launch slot for the entire
                // flight. Release that space as the formation travels to its stop.
                double span = Math.max(1, ring.logicalFire - ring.start);
                ring.center = ring.origin.lerp(ring.approach.stop(), Math.clamp(1 - (ring.logicalFire - now) / span, 0, 1));
            }
            return true;
        }
        if (ring.phase == GATHER) {
            if (now >= ring.assemble) ring.phase(APPROACH, now);
            return true;
        }
        Vec3 target = ring.drill == null ? player.getBoundingBox().getCenter() : ring.approach.target();
        if (ring.phase == APPROACH) {
            if (ring.drill == null) {
                if (now - ring.entered > 1200) return false;
                attackRoute(terrain, ring, target, now, searchAllowed);
                aim(ring, target);
            }
            if (ring.waypoint >= ring.route.size()) return true;
            Vec3 destination = ring.route.get(ring.waypoint);
            Vec3 delta = destination.subtract(ring.center);
            double distance = delta.length(), step = StormMotion.CRUISE / 20.0;
            Vec3 next = distance <= step ? destination : ring.center.add(delta.scale(step / distance));
            if (ring.drill == null && !StormRingNavigation.clear(terrain, ring.center, next)) {
                resetRoute(ring);
                return true;
            }
            ring.velocity = next.subtract(ring.center).scale(20);
            ring.center = next;
            if (distance <= step + 1e-8 && ++ring.waypoint == ring.route.size()) {
                ring.phase(HOLDING, now);
                ring.velocity = Vec3.ZERO;
            }
            return true;
        }
        if (ring.drill == null) {
            if (ring.goalTarget != null && target.distanceToSqr(ring.goalTarget) >= 4) {
                resetRoute(ring);
                ring.phase(APPROACH, now);
                return true;
            }
            aim(ring, target);
        }
        if (now - ring.entered > 40) return false;
        if (ring.ready(now)) fire(level, ring, now);
        return true;
    }

    private static void attackRoute(StormRingNavigation.Terrain terrain, Ring ring, Vec3 target, long now, boolean searchAllowed) {
        if (ring.goalTarget != null && target.distanceToSqr(ring.goalTarget) >= 4) resetRoute(ring);
        if (ring.search != null) {
            if (searchAllowed && ring.search.advance(terrain, SEARCH_SLICE)) {
                ring.route = ring.search.route();
                ring.search = null;
                ring.retry = now + 8;
            }
            return;
        }
        if (!ring.route.isEmpty() || now < ring.retry) return;
        Vec3 delta = target.subtract(ring.center);
        double distance = delta.length();
        ring.goal = distance <= FIRE_DISTANCE ? ring.center : target.subtract(delta.scale(FIRE_DISTANCE / distance));
        ring.goalTarget = target;
        if (StormRingNavigation.clear(terrain, ring.center, ring.goal)) {
            ring.route = List.of(ring.goal);
        } else {
            ring.search = new StormRingNavigation.Search(ring.center, ring.goal, StormRingNavigation.ATTACK_MARGIN);
        }
    }

    private static void resetRoute(Ring ring) {
        ring.search = null;
        ring.route = List.of();
        ring.waypoint = 0;
        ring.velocity = Vec3.ZERO;
        ring.retry = 0;
    }

    private static void aim(Ring ring, Vec3 target) {
        Vec3 direction = target.subtract(ring.center);
        if (direction.lengthSqr() < 1e-6) return;
        ring.axis = direction.normalize();
        ring.right = StormRingGeometry.right(ring.axis, ring.right);
    }

    private static void fire(ServerLevel level, Ring ring, long now) {
        ring.velocity = Vec3.ZERO;
        ring.phase(FIRING, now);
        ring.beam = new StormRingBeam(level, ring.center, ring.axis, now, ring.drill != null,
                ring.drill == null ? LongSet.of() : ring.drill.cargo());
    }

    void sendBlasts(StormIdentity identity, Iterable<BlockPos> removed, Consumer<ClientboundStormBlastPacket> send) {
        for (BlockPos pos : removed) navigationChanged(pos);
        var batch = new ArrayList<ClientboundStormBlastPacket.CellGroup>();
        int count = 0;
        for (var group : ClientboundStormBlastPacket.group(removed)) {
            if (count + group.cells().length > ClientboundStormBlastPacket.MAX_ENTRIES
                    || batch.size() >= ClientboundStormBlastPacket.MAX_SECTIONS) {
                send.accept(new ClientboundStormBlastPacket(identity, ++blastRevision, List.copyOf(batch)));
                batch.clear();
                count = 0;
            }
            batch.add(group);
            count += group.cells().length;
        }
        if (!batch.isEmpty()) send.accept(new ClientboundStormBlastPacket(identity, ++blastRevision, List.copyOf(batch)));
    }
}
