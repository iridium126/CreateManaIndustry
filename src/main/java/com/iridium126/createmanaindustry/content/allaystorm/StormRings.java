package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket.Frame;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import static com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry.*;

final class StormRings {
    private static final int[] NO_ROSTER = new int[0];
    private static final int DRILL_CHECKS_PER_TICK = 32, DRILL_CHECKS_PER_TARGET = 6;
    private final Ring[] rings = new Ring[CAPACITY];
    private long blastRevision;
    private double orbitAngle;
    private final ArrayList<BlockPos> pendingEdits = new ArrayList<>();
    private final ArrayList<StormRingDrill> drills = new ArrayList<>();
    final StormAttackStats stats = new StormAttackStats();

    private static final class Ring {
        final int slot, id;
        final int[] roster;
        final UUID target;
        final StormRingDrill drill;
        final StormRingDrill.Approach approach;
        final long start, assemble;
        final BitSet released = new BitSet(MEMBERS);
        int phase = GATHER;
        long entered, ready = Long.MIN_VALUE;
        Vec3 center, axis, right, velocity = Vec3.ZERO;
        StormRingBeam beam;
        boolean submitted, ended;
        StormBlast.Result drillResult;

        Ring(int slot, int id, int[] roster, UUID target, long start, long assemble,
             Vec3 center, Vec3 axis, Vec3 right, StormRingDrill drill, StormRingDrill.Approach approach) {
            this.slot = slot;
            this.id = id;
            this.roster = roster;
            this.target = target;
            this.start = start;
            this.assemble = assemble;
            this.center = center;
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
        java.util.Arrays.fill(rings, null);
        drills.clear();
        pendingEdits.clear();
        blastRevision = 0;
        orbitAngle = 0;
    }

    ClientboundStormRingPacket snapshot(StormIdentity identity, long tick) {
        var frames = new ArrayList<Frame>();
        for (Ring ring : rings) if (ring != null) frames.add(ring.frame(true));
        return frames.isEmpty() ? null : new ClientboundStormRingPacket(identity, tick, List.copyOf(frames));
    }

    int active() {
        int count = 0;
        for (Ring ring : rings) if (ring != null) count++;
        return count;
    }

    int drillCapacity() {
        int active = 0;
        for (Ring ring : rings) if (ring != null && ring.drill != null) active++;
        return Math.max(0, Math.min(CAPACITY - PLAYER_SLOTS - active, CAPACITY - active() ) - drills.size());
    }

    void drill(StormRingDrill drill) {
        drills.add(drill);
    }

    void terrainEdited(List<BlockPos> positions) {
        pendingEdits.addAll(positions);
    }

    void ready(long sample, int phase, int[] ids) {
        if (phase != HOLDING) return;
        for (int id : ids) for (Ring ring : rings) {
            if (ring != null && ring.id == id && ring.phase == phase
                    && sample >= ring.entered && sample > ring.ready) ring.ready = sample;
        }
    }

    void dead(int member, BitSet reserved) {
        for (Ring ring : rings) if (ring != null) {
            for (int rank = 0; rank < MEMBERS; rank++) {
                if (ring.roster[rank] == member && !ring.released.get(rank)) {
                    ring.released.set(rank);
                    reserved.clear(member);
                    return;
                }
            }
        }
    }

    void tick(ServerLevel level, AllayStormData data, Vec3 stormCenter, List<ServerPlayer> observers,
              List<ServerPlayer> due, BitSet reserved, StormMemberReturns.Release released,
              Supplier<StormNearbyRoster> nearby, IntSupplier ids,
              Consumer<ClientboundStormRingPacket> send, Consumer<ClientboundStormBlastPacket> blast) {
        long now = level.getGameTime();
        var identity = StormIdentity.of(level, data);
        var changed = new Frame[CAPACITY];
        var observerById = new java.util.HashMap<UUID, ServerPlayer>();
        for (ServerPlayer player : observers) observerById.put(player.getUUID(), player);
        for (Ring ring : rings) if (ring != null) {
            ServerPlayer target = observerById.get(ring.target);
            boolean targetValid = ring.drill != null ? ring.drill.valid().getAsBoolean()
                    : target != null && target.isAlive() && !target.isSpectator();
            var oldPhase = ring.phase;
            boolean keep = ring.phase == FIRING
                    ? (ring.drill == null || targetValid) && ring.beam.advance(level, now, ring.drill == null,
                        point -> blast(level, ring, point))
                    : targetValid && ring.alive() >= READY_MEMBERS && advanceRing(level, ring, target, now);
            if (!keep) {
                ring.ended = true;
                if (ring.drill != null && (!ring.submitted || ring.drillResult != null))
                    ring.drill.completion().accept(ring.drillResult);
                StormAttackMembers.releaseUnfinished(reserved, ring.roster, ring.released);
                for (int rank = 0; rank < MEMBERS; rank++) if (!ring.released.get(rank))
                    released.accept(ring.roster[rank], ring.center, 2);
                rings[ring.slot] = null;
                changed[ring.slot] = new Frame(ring.slot, ring.id, END, ring.drill != null, 0, Vec3.ZERO, Vec3.ZERO,
                        Vec3.ZERO, Vec3.ZERO, NO_ROSTER, null);
            } else if (ring.phase != oldPhase || (ring.phase == APPROACH || ring.phase == HOLDING) && (now & 1) == 0) {
                changed[ring.slot] = ring.frame(false);
            }
        }
        if (!due.isEmpty()) schedule(level, data, stormCenter, due, reserved, nearby, ids, now, changed);
        scheduleDrills(level, data, stormCenter, reserved, nearby, ids, now, changed);
        var frames = new ArrayList<Frame>();
        for (Frame frame : changed) if (frame != null) frames.add(frame);
        if (!frames.isEmpty()) send.accept(new ClientboundStormRingPacket(identity, now, List.copyOf(frames)));
        sendBlasts(identity, pendingEdits, blast);
        pendingEdits.clear();
    }

    private void blast(ServerLevel level, Ring ring, Vec3 point) {
        ring.submitted = true;
        StormRingDrill drill = ring.drill;
        StormBlast.enqueue(level, point, 5, drill == null ? unused -> true
                : pos -> drill.valid().getAsBoolean() && drill.mask().test(pos), List.of(), drill != null, result -> {
            terrainEdited(result.removed());
            if (drill != null) {
                ring.drillResult = result;
                if (ring.ended) drill.completion().accept(result);
            }
        });
    }

    private void scheduleDrills(ServerLevel level, AllayStormData data, Vec3 stormCenter, BitSet reserved,
                                Supplier<StormNearbyRoster> nearby, IntSupplier ids, long now, Frame[] changed) {
        if (drills.isEmpty()) return;
        int available = StormAttackMembers.available(data.count, data.dead, reserved);
        int activeDrills = 0;
        for (Ring ring : rings) if (ring != null && ring.drill != null) activeDrills++;
        int[] budget = {DRILL_CHECKS_PER_TICK};
        for (StormRingDrill drill : drills) {
            int slot = available >= MEMBERS && activeDrills < CAPACITY - PLAYER_SLOTS && budget[0] > 0
                    ? openSlot(changed) : CAPACITY;
            Vec3 target = slot < CAPACITY ? drill.target(level) : null;
            if (target != null) {
                var aim = new StormRingDrill.Approach[1];
                int[] checks = {DRILL_CHECKS_PER_TARGET};
                Vec3 center = nextCenter(data, stormCenter, candidate -> {
                    if (checks[0] == 0 || budget[0] == 0) return false;
                    for (var station : drill.stations(candidate, target, stop -> stationAvailable(drill, stop))) {
                        checks[0]--;
                        budget[0]--;
                        if (drill.visible(level, station.stop(), target) && drill.clear(level, candidate, station.stop())) {
                            aim[0] = station;
                            return true;
                        }
                        if (checks[0] == 0 || budget[0] == 0) break;
                    }
                    return false;
                });
                if (center != null && assemble(level, slot, center, target, null, drill, aim[0], reserved,
                        nearby, ids, now, changed)) {
                    available -= MEMBERS;
                    activeDrills++;
                    continue;
                }
            }
            drill.completion().accept(null);
        }
        drills.clear();
    }

    private void schedule(ServerLevel level, AllayStormData data, Vec3 stormCenter, List<ServerPlayer> due,
                          BitSet reserved, Supplier<StormNearbyRoster> nearby, IntSupplier ids, long now, Frame[] changed) {
        int available = -1;
        int active = 0;
        for (Ring ring : rings) if (ring != null && ring.drill == null) active++;
        for (var player : due) {
            if (active >= ServerConfig.stormRingMaxActive) {
                stats.count(StormAttackStats.Reason.CAPACITY);
                break;
            }
            if (available < 0) available = StormAttackMembers.available(data.count, data.dead, reserved);
            if (available < MEMBERS) {
                stats.count(data.aliveCount() < MEMBERS ? StormAttackStats.Reason.TOO_FEW : StormAttackStats.Reason.RESERVED);
                break;
            }
            int slot = openSlot(changed);
            if (slot == CAPACITY) break;
            Vec3 target = player.getBoundingBox().getCenter();
            Vec3 center = nextCenter(data, stormCenter, unused -> true);
            if (center == null || !assemble(level, slot, center, target, player.getUUID(), null, null,
                    reserved, nearby, ids, now, changed)) continue;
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

    private boolean assemble(ServerLevel level, int slot, Vec3 center, Vec3 target, UUID player,
                             StormRingDrill drill, StormRingDrill.Approach approach, BitSet reserved,
                             Supplier<StormNearbyRoster> nearby, IntSupplier ids, long now, Frame[] changed) {
        Vec3 delta = target.subtract(center);
        Vec3 axis = delta.lengthSqr() < 1e-6 ? new Vec3(0, 1, 0) : delta.normalize();
        Vec3 right = StormRingGeometry.right(axis, Vec3.ZERO);
        var slots = new Vec3[MEMBERS];
        for (int rank = 0; rank < MEMBERS; rank++) slots[rank] = center.add(offset(axis, right, rank, 0));
        var selection = nearby.get().match(slots, level.random.nextInt());
        if (selection.members().length != MEMBERS) return false;
        long start = now + 4;
        long assembled = start + Math.round(20 * StormNearbyRoster.gatherSeconds(
                selection.farthest(), StormMotion.INTERCEPT - RADIUS * SPIN));
        var ring = new Ring(slot, ids.getAsInt(), selection.members(), player, start, assembled,
                center, axis, right, drill, approach);
        rings[slot] = ring;
        StormAttackMembers.reserve(reserved, ring.roster);
        changed[slot] = ring.frame(true);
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
                boolean free = true;
                for (Ring ring : rings) {
                    if (ring != null && StormRingOrbit.overlaps(ring.center, center)) {
                        free = false;
                        break;
                    }
                }
                if (free && fits.test(center)) return center;
            }
        }
        return null;
    }

    private boolean advanceRing(ServerLevel level, Ring ring, ServerPlayer player, long now) {
        if (ring.phase == GATHER) {
            if (now >= ring.assemble) ring.phase(APPROACH, now);
            return true;
        }
        if (ring.phase == APPROACH) {
            if (now - ring.entered > 1200) return false;
            Vec3 target = ring.approach == null ? player.getBoundingBox().getCenter() : ring.approach.target();
            double standOff = ring.approach == null ? FIRE_DISTANCE : ring.approach.standOff();
            Vec3 delta = target.subtract(ring.center);
            double distance = delta.length();
            if (distance > 1e-3) {
                ring.axis = delta.scale(1 / distance);
                ring.right = StormRingGeometry.right(ring.axis, ring.right);
            }
            double step = Math.clamp(distance - standOff, 0, StormMotion.CRUISE / 20.0);
            Vec3 next = ring.center.add(ring.axis.scale(step));
            if (ring.drill != null && !ring.drill.clear(level, ring.center, next)) return false;
            ring.velocity = ring.axis.scale(step * 20);
            ring.center = next;
            if (distance - step <= standOff + 1e-5) {
                ring.phase(HOLDING, now);
                ring.velocity = Vec3.ZERO;
            }
            return true;
        }
        if (now - ring.entered > 40) return false;
        if (ring.ready(now)) {
            if (ring.drill != null && (!ring.drill.clear(level, ring.center, ring.center)
                    || !ring.drill.visible(level, ring.center, ring.approach.target()))) return false;
            ring.phase(FIRING, now);
            ring.beam = new StormRingBeam(level, ring.center, ring.axis, now);
        }
        return true;
    }

    private void sendBlasts(StormIdentity identity, List<BlockPos> removed, Consumer<ClientboundStormBlastPacket> send) {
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
