package com.iridium126.createmanaindustry.content.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.*;
import static com.iridium126.createmanaindustry.content.allaystorm.StormCarryCrew.*;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.StormBodyFlight.Round;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Server-owned construction, rigid-body control, and attack lifecycle for one storm. */
final class StormStructureController {
    private static final int MAX_TICKETS = 32, CACHE_SIZE = 4096;
    static final double TRIAL_OBSERVE_RANGE = 196.0;
    private static final long TRIAL_GRACE_TICKS = 100;
    private static final double TRIAL_ABANDON_RANGE = 160.0, TRIAL_DIG_RANGE = 192.0;
    private static final long GATHER_TIMEOUT = 3600, FLIGHT_TIMEOUT = 300;
    private static final long LIFT_TIMEOUT = 1200, ORBIT_ACQUISITION_TIMEOUT = 1200, ORBIT_RECOVERY_GRACE = 1200;
    private static final TicketType<UUID> TICKET = TicketType.create("cmi_storm_geode", UUID::compareTo);
    private static final Map<MinecraftServer, Work> SERVER_WORK = new IdentityHashMap<>();
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, Thread.ofPlatform()
            .daemon().name("cmi-geode-", 0).factory());
    private static final Direction[] SIDES = Direction.values();

    private final ServerLevel level;
    private final ArrayList<FormationTask> active = new ArrayList<>();
    private final LinkedHashMap<Long, StormGeodeSeed.Candidate> cache = new LinkedHashMap<>(128, .75f, true);
    private final Map<Long, Long> cooldown = new HashMap<>();
    private final Map<UUID, Long> settled = new HashMap<>();
    private StormGeodeSeed replay;
    private boolean resolved;
    private int siteCursor;
    StormWarehouse inventory;
    private CompletableFuture<Map<Long, StormGeodeSeed.Candidate>> scan;
    final StormAttackStats stats = new StormAttackStats();

    private static final class Work {
        int tickets, reserved;
        final ChaseBudget chase = new ChaseBudget();
    }
    private record CrewLayout(List<BlockPos> blocks, List<BlockPos> basalt) {}
    record GeodeInfo(double x, double z, int topY, double extent,
                     int minX, int maxX, int minZ, int maxZ) {}

    static boolean clearOfMouth(double bottom, double mouth) { return bottom > mouth + 1; }
    static boolean withinOrbit(Vec3 at, Vec3 goal) { return at.distanceToSqr(goal) < 144; }

    static boolean orbitExpired(long now, long orbitStarted, long lastReadyTick) {
        return lastReadyTick < 0 ? now - orbitStarted > ORBIT_ACQUISITION_TIMEOUT
                : now - lastReadyTick > ORBIT_RECOVERY_GRACE;
    }

    static List<CarrySeat> surface(List<BlockPos> blocks, List<BlockPos> basalt, BlockPos anchor) {
        if (basalt.isEmpty()) return List.of();
        var solid = new LongOpenHashSet();
        var exterior = new LongOpenHashSet();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos pos : blocks) {
            solid.add(pos.asLong());
            minX = Math.min(minX, pos.getX() - 1);
            minY = Math.min(minY, pos.getY() - 1);
            minZ = Math.min(minZ, pos.getZ() - 1);
            maxX = Math.max(maxX, pos.getX() + 1);
            maxY = Math.max(maxY, pos.getY() + 1);
            maxZ = Math.max(maxZ, pos.getZ() + 1);
        }
        var steps = new ArrayDeque<BlockPos>();
        var first = new BlockPos(minX, minY, minZ);
        exterior.add(first.asLong());
        steps.add(first);
        while (!steps.isEmpty()) {
            var cell = steps.removeFirst();
            for (Direction side : SIDES) {
                var next = cell.relative(side);
                if (next.getX() < minX || next.getX() > maxX || next.getY() < minY || next.getY() > maxY
                        || next.getZ() < minZ || next.getZ() > maxZ || solid.contains(next.asLong())
                        || !exterior.add(next.asLong())) continue;
                steps.addLast(next);
            }
        }
        var assigned = new LongOpenHashSet();
        for (BlockPos pos : basalt) for (Direction side : SIDES) {
            long air = pos.relative(side).asLong();
            if (exterior.contains(air)) assigned.add(air);
        }
        long[] ordered = assigned.toLongArray();
        Arrays.sort(ordered);
        var result = new ArrayList<CarrySeat>(ordered.length);
        for (long air : ordered) result.add(seatAt(BlockPos.of(air).subtract(anchor).asLong()));
        return result;
    }

    StormStructureController(ServerLevel level) {
        this.level = level;
    }

    private Work work() { return SERVER_WORK.computeIfAbsent(level.getServer(), unused -> new Work()); }
    private StormStructureData data() { return StormStructureData.get(level.getServer()); }

    StormChase navigation;
    StormTerrainHeight terrain;
    final StormSphereAttack spheres = new StormSphereAttack();
    private TrialExcavation trial;
    private TrialAssembly returning;
    private int trialCursor;
    private long trialRetry, trialPauseSince = Long.MIN_VALUE;
    private long trialUpperCheck = Long.MIN_VALUE;
    private boolean trialUpperCached;
    private String trialReason;
    private String trialIdle = "idle";
    private long returnRetry;

    private boolean hasChamber() {
        for (var site : active) if (site.round == Round.CHAMBER) return true;
        return false;
    }

    String trialStatus() {
        if (returning != null) return "rollback";
        if (trial != null) return trial.status();
        if (hasChamber()) return "airborne";
        long retry = trialRetry - level.getGameTime();
        if (trialReason != null && retry > 0) return trialReason + " retry=" + retry + "t";
        return trialIdle;
    }

    private void closeTrial(boolean unloading) {
        if (trial == null) return;
        wells.cancel(trial.shaftId);
        finishTrial(unloading);
    }

    private void finishTrial(boolean unloading) {
        trial.close();
        trial = null;
        trialPauseSince = Long.MIN_VALUE;
        trialUpperCheck = Long.MIN_VALUE;
        trialUpperCached = false;
        trialRetry = level.getGameTime() + 600;
        if (!unloading) data().trial(level.dimension().location(), null);
    }

    static boolean withinTrialObservation(double px, double pz, double x, double z) {
        double dx = px - x, dz = pz - z;
        return dx * dx + dz * dz <= TRIAL_OBSERVE_RANGE * TRIAL_OBSERVE_RANGE;
    }

    static boolean trialMovedAway(double dx, double dz) {
        return dx * dx + dz * dz > TRIAL_ABANDON_RANGE * TRIAL_ABANDON_RANGE;
    }

    private boolean observedTrial(Set<UUID> observers, double x, double z) {
        for (var id : observers) {
            var player = level.getServer().getPlayerList().getPlayer(id);
            if (player == null) return true; // synthetic GameTest observer
            if (player.level() != level) continue;
            if (withinTrialObservation(player.getX(), player.getZ(), x, z)) return true;
        }
        return false;
    }

    private void suspendTrial(long now) {
        if (trial == null) return;
        wells.cancel(trial.shaftId);
        trial.suspend(now);
        trialPauseSince = Long.MIN_VALUE;
        trialRetry = now;
    }

    private void abandonTrial(long now) {
        if (trial != null) {
            wells.cancel(trial.shaftId);
            trial.close();
            trial = null;
        }
        trialPauseSince = Long.MIN_VALUE;
        trialUpperCheck = Long.MIN_VALUE;
        trialUpperCached = false;
        data().trial(level.dimension().location(), null);
        trialRetry = now;
    }

    private void trialTick(AllayStormData storm, StormIdentity identity, Vec3 center, boolean enabled,
                           Set<UUID> observers, StormRings rings, IntSupplier ids, long now) {
        if (returning != null) {
            if (now < returnRetry) return;
            try {
                if (returning.rollback()) returning = null;
            } catch (RuntimeException rejected) {
                returnRetry = now + 200;
                CreateManaIndustry.LOGGER.warn("Trial return blocked, retaining frozen plot {}",
                        returning.body.id(), rejected);
            }
            return;
        }
        if (!TrialExcavation.eligible(storm, enabled)) {
            trialIdle = !storm.active ? "idle" : !enabled ? "idle (terrain or Sable unavailable)"
                    : "idle (need " + TrialExcavation.MEMBERS + " alive)";
            trialReason = null;
            closeTrial(false);
            return;
        }
        var dimension = level.dimension().location();
        var saved = data();
        if (trial != null && hasChamber()) {
            if (!trial.tick(now, rings, inventory)) {
                trialReason = trial.failure();
                CreateManaIndustry.LOGGER.debug("Trial chamber {} stopped: {}", new ChunkPos(trial.dig.chunk()), trialReason);
                closeTrial(false);
                return;
            }
            wells.track(trial.shaftId, trial.shaft, trial.rim + 2);
            return;
        }
        if (trial != null) {
            var ref = trial.reference();
            if (trialMovedAway(ref.getX() + .5 - center.x, ref.getZ() + .5 - center.z)) {
                abandonTrial(now);
                trialIdle = "searching loaded starts";
                return;
            }
        }
        if (trial == null) {
            if (hasChamber() || now < trialRetry) return;
            var dig = saved.trials.get(dimension);
            if (dig != null && dig.epoch() != identity.epoch()) {
                saved.trial(dimension, null);
                dig = null;
            }
            if (dig != null) {
                var chunk = new ChunkPos(dig.chunk());
                if (Math.hypot(chunk.getMinBlockX() + 8 - center.x, chunk.getMinBlockZ() + 8 - center.z) > TRIAL_DIG_RANGE) {
                    saved.trial(dimension, null);
                    dig = null;
                }
            }
            double observeX, observeZ;
            if (dig != null) {
                var chunk = new ChunkPos(dig.chunk());
                observeX = chunk.getMinBlockX() + 8;
                observeZ = chunk.getMinBlockZ() + 8;
            } else {
                observeX = center.x;
                observeZ = center.z;
            }
            if (!observedTrial(observers, observeX, observeZ)) {
                trialIdle = "unobserved";
                return;
            }
            trialIdle = "searching loaded starts";
            if (dig == null) {
                if (now % 4 != 0) return;
                // Survey uses no Sable slot. Only launch and assembly compete for one.
                dig = TrialExcavation.discover(level, center, identity.epoch(), trialCursor, now);
                trialCursor = (trialCursor + 8) % 289;
                if (dig == null) return;
                saved.trial(dimension, dig);
                var chunk = new ChunkPos(dig.chunk());
                if (!observedTrial(observers, chunk.getMinBlockX() + 8, chunk.getMinBlockZ() + 8)) {
                    trialIdle = "unobserved";
                    return;
                }
            }
            trialReason = null;
            trial = new TrialExcavation(level, dig, WORKERS, ids.getAsInt());
            trialPauseSince = Long.MIN_VALUE;
            trialUpperCheck = Long.MIN_VALUE;
            trialUpperCached = false;
        }
        var ref = trial.reference();
        if (!observedTrial(observers, ref.getX() + .5, ref.getZ() + .5)) {
            if (trial.suspended()) {
                trialIdle = "unobserved";
                return;
            }
            if (trialPauseSince == Long.MIN_VALUE) trialPauseSince = now;
            if (now - trialPauseSince > TRIAL_GRACE_TICKS) {
                suspendTrial(now);
                trialIdle = "unobserved";
                return;
            }
            trial.pause(now);
            wells.cancel(trial.shaftId);
            return;
        }
        if (trial.quarry != null && occludedByUpperGeode(trial, center, now)) {
            if (trial.suspended()) {
                trialIdle = "waiting for upper geode";
                return;
            }
            if (trialPauseSince == Long.MIN_VALUE) trialPauseSince = now;
            if (now - trialPauseSince > TRIAL_GRACE_TICKS) {
                suspendTrial(now);
                trialIdle = "waiting for upper geode";
                return;
            }
            trial.pause(now);
            wells.cancel(trial.shaftId);
            return;
        }
        trialPauseSince = Long.MIN_VALUE;
        if (trial.suspended()) {
            var dig = saved.trials.get(dimension);
            if (dig == null || dig.epoch() != identity.epoch()) {
                trial.close();
                trial = null;
                return;
            }
            trial.close();
            trial = new TrialExcavation(level, dig, WORKERS, ids.getAsInt());
            trialUpperCheck = Long.MIN_VALUE;
            trialUpperCached = false;
        } else if (trial.paused()) {
            trial.resume(now);
        }
        if (!trial.tick(now, rings, inventory)) {
            trialReason = trial.failure();
            CreateManaIndustry.LOGGER.debug("Trial chamber {} stopped: {}", new ChunkPos(trial.dig.chunk()), trialReason);
            closeTrial(false);
            return;
        }
        if (trial.absorbedDirty()) {
            saved.trial(dimension, trial.digState());
            trial.clearAbsorbedDirty();
        }
        wells.track(trial.shaftId, trial.shaft, trial.rim + 2);
        if (!trial.ready || hasChamber() || freeSlots() <= 0) return;
        var q = trial.quarry;
        var site = new TrialChamberTask(ids.getAsInt(), q.anchor, Vec3.atCenterOf(q.anchor));
        site.shaft = site.naturalCenter;
        site.approach = new Vec3(site.shaft.x, trial.rim + 2, site.shaft.z);
        site.shaftRadius = q.radius;
        site.grid = trial.shaft;
        site.gridId = trial.shaftId;
        site.radius = q.radius;
        site.reservation = true;
        site.seats = trial.seats();
        site.beginGather(now);
        site.routes = trial.routes;
        site.reachable.set(0, site.seats.size());
        work().reserved++;
        active.add(site);
    }

    int freeSlots() {
        return data().free(ServerConfig.stormGeodeMaxSublevels,work().reserved);
    }

    boolean canBuild(AllayStormData storm) {
        return inventory != null && storm.active && !synced.isEmpty()
                && storm.aliveCount() >= StormAttackKind.SPHERE.minMembers();
    }

    boolean naturalBusy() {
        for (var site : active) if (site.round == Round.NATURAL) return true;
        return false;
    }

    private boolean targetNatural(ServerPlayer player) {
        GeodeAttackTask best = null;
        double distance = Double.POSITIVE_INFINITY;
        for (var task : active) if (task instanceof GeodeAttackTask site && site.canFire()) {
            double d = site.center().distanceToSqr(player.position());
            if (d >= distance) continue;
            best = site;
            distance = d;
        }
        if (best == null) return false;
        best.target = player.getUUID();
        return true;
    }

    boolean occupiedAt(BlockPos origin) {
        for (var other : active) if (other instanceof SphereAssemblyTask && other.phase == GATHER
                && other.origin.distSqr(origin) < 144) return true;
        return false;
    }

    void registerSphere(BlockPos origin, AllayStormData storm, Vec3 center, ServerPlayer player, BlockPos mountain,
                        StormMemberRegistry reserved, IntSupplier ids, StormIdentity identity, Consumer<Frame> send) {
        registerSphere(origin, storm, center, player, mountain, reserved, ids, identity, send, null);
    }

    void requestQuarry(AllayStormData storm, Vec3 center, StormMemberRegistry reserved, IntSupplier ids,
                       StormIdentity identity, Consumer<Frame> send) {
        if (trial == null || freeSlots() <= 0 || inventory.available() < StormSphere.CELLS.size()) return;
        var strike = trial.next(center);
        if (strike == null) return;
        if (occupiedAt(strike.origin)) { strike.end(); return; }
        registerSphere(strike.origin, storm, center, null, null, reserved, ids, identity, send, strike);
    }

    private void registerSphere(BlockPos origin, AllayStormData storm, Vec3 center, ServerPlayer player, BlockPos mountain,
                        StormMemberRegistry reserved, IntSupplier ids, StormIdentity identity, Consumer<Frame> send,
                        TrialExcavation.Strike strike) {
        Vec3 at = Vec3.atCenterOf(origin);
        var site = new SphereAssemblyTask(ids.getAsInt(), origin, at);
        site.sphere = new StormSphere(inventory);
        site.strike = strike;
        site.round = strike != null ? Round.QUARRY : player == null ? Round.MOUNTAIN : Round.PLAYER;
        site.target = player == null ? null : player.getUUID();
        site.mountain = mountain;
        site.radius = 4.5;
        site.shaftRadius = 0;
        site.approach = at;
        site.gatherDuration = StormSphereAttack.duration(center.distanceTo(at), AllayStormData.vortexRadius(storm.count));
        site.phase = GATHER;
        site.seats = StormSphere.SEATS;
        if (!site.staffSphere(storm,reserved)) {
            if (strike != null) strike.end();
            spheres.stats.count(StormAttackStats.Reason.TOO_FEW);
            return;
        }
        active.add(site);
        work().reserved++;
        site.reservation = true;
        site.elect(synced);
        site.publishRoster(identity,send);
    }

    boolean allowFallback() {
        return !naturalBusy();
    }

    boolean advanceSpheres(AllayStormData storm, Vec3 center, boolean fallback, StormMemberRegistry reserved,
                           StormMemberReturns.Release release, StormIdentity identity, Consumer<Frame> send) {
        boolean occupied = false;
        for (var it = active.iterator(); it.hasNext();) {
            var site = it.next();
            if (site instanceof SphereAssemblyTask projectile && site.phase == GATHER
                    && ((!fallback && site.round == Round.PLAYER)
                    || !projectile.gatherSphere(storm,center,reserved,release,identity,send))) {
                it.remove();
                site.end(identity,reserved,release,send);
                continue;
            }
            if (site.round == Round.MOUNTAIN) occupied = true;
        }
        return occupied;
    }

    boolean available() {
        return CreateManaIndustry.SABLE_ACTIVE && ServerConfig.stormGeodeMaxSublevels > 0
                && StormBlast.permitsTerrain(level) && StormSableBodies.ready(level);
    }

    void tick(AllayStormData storm, Vec3 center, List<ServerPlayer> due, Set<UUID> observers, StormMemberRegistry reserved,
              StormMemberReturns.Release release, StormRings rings, IntSupplier ids, Consumer<Frame> send) {
        long now = level.getGameTime();
        var identity = StormIdentity.of(level, storm);
        if (observers != synced) {
            synced.clear();
            synced.addAll(observers);
        }
        boolean enabled = available();
        if (!enabled && returning == null && CreateManaIndustry.SABLE_ACTIVE && now % 20 == 0
                && StormSableBodies.ready(level) && !hasChamber()) recoverMove();
        if (navigation != null && (!enabled || !canBuild(storm))) navigation.evidence(null);
        wells.begin(identity, storm.active);
        if (!enabled && CreateManaIndustry.SABLE_ACTIVE && now % 20 == 0)
            StormSableBodies.cancelDisabledFlights(level);
        if (enabled && now % 20 == 0) {
            // Only new geode attacks need the alive-member threshold; flights already in
            // progress keep advancing through the site loop below.
            boolean recruiting = storm.active
                    && storm.aliveCount() >= StormAttackKind.GEODE.minMembers();
            if (lastRestore != now) restore(center, now, ids, recruiting, storm, reserved, send, release);
            if (recruiting && freeSlots() > 0) {
                search(center);
                openSites(center, now, ids);
            }
        }
        trialTick(storm, identity, center, enabled, observers, rings, ids, now);
        var sites = List.copyOf(active);
        int first = sites.isEmpty() ? 0 : Math.floorMod(siteCursor++, sites.size());
        for (int offset = 0; offset < sites.size(); offset++) {
            FormationTask site = sites.get((first + offset) % sites.size());
            boolean allowed = enabled && (storm.active || site.inFlightAfterStop())
                    && (site.round != Round.CHAMBER || storm.aliveCount() >= TrialExcavation.MEMBERS)
                    && site.inRange(center)
                    && (!(site instanceof GeodeAttackTask geode) || !occludedByUpper(geode));
            if (!allowed || !site.advance(storm, center, observers, now, identity, reserved, release, rings, ids, send)) {
                site.end(identity, reserved, release, send);
                active.remove(site);
            }
            if (storm.active && site instanceof GeodeAttackTask geode && geode.rimReady) {
                wells.track(geode.shaftId, site.shaft, site.approach, (float) site.shaftRadius,
                        !site.closed && site.phase == 0 && !geode.excavated);
            }
        }
        wells.publish(identity, center, storm.count, send);
        for (ServerPlayer player : due) targetNatural(player);
    }

    private final StormShaftRegistry wells = new StormShaftRegistry();

    // A stop followed by a new summon can happen between two level ticks.
    // Detach the old crew before its reservation table is reused. Already
    // launched projectiles and queued impacts finish independently.
    void stopStorm(StormIdentity identity, StormMemberRegistry reserved, Consumer<Frame> send) {
        spheres.reset();
        closeTrial(false);
        active.removeIf(site -> {
            if (site.inFlightAfterStop()) {
                site.releaseCrew(reserved, (member, point, margin) -> {});
                return false;
            }
            site.end(identity, reserved, (member, point, margin) -> {}, send);
            return true;
        });
        lastRestore = Long.MIN_VALUE;
    }

    void unload() {
        if (scan != null) scan.cancel(false);
        closeTrial(true);
        if (returning != null) returning.close();
        for (FormationTask site : active) site.unload();

        if (CreateManaIndustry.SABLE_ACTIVE) StormSableBodies.unload(level);
        active.clear();
        lastRestore = Long.MIN_VALUE;
        wells.clear();
    }

    void terrainChanged(BlockPos pos) {
        for (FormationTask task : active) {
            if (!(task instanceof GeodeAttackTask site)) continue;
            boolean shellChanged = site.phase == GATHER
                    && (site.body == null ? site.footprint.contains(pos.asLong()) : site.body.owns(pos));
            if (shellChanged) site.crewDirty = true;
            if (shellChanged || site.phase <= GATHER && site.routeBounds != null
                    && site.routeBounds.contains(pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5))
                site.routeRevision++;
            if (site.phase > GATHER || site.shaft == null || pos.getY() < Mth.floor(site.shaft.y)
                    || !site.horizontal(pos.getX() + .5, pos.getZ() + .5)) continue;
            site.dirtyColumns.add(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        }
    }

    static void stop(MinecraftServer server) {
        SERVER_WORK.remove(server);
        if (CreateManaIndustry.SABLE_ACTIVE) StormSableBodies.stop(server);
    }

    private final Set<UUID> synced = new HashSet<>();
    Set<UUID> observers(List<ServerPlayer> active) {
        synced.clear();
        for (var player : active) synced.add(player.getUUID());
        return synced;
    }

    private UUID nearest(Set<UUID> observers, Vec3 goal) {
        if (observers.size() == 1) return observers.iterator().next();
        return StormArrival.nearest(observers, goal, id -> {
            var player = level.getPlayerByUUID(id);
            return player == null ? null : player.position();
        });
    }

    void ready(UUID observer, List<Arrival> arrivals) {
        for (Arrival arrival : arrivals) for (FormationTask site : active) {
            if (site.id != arrival.id() || site.revision != arrival.revision() || site.members == null
                    || site.phase != GATHER && site.phase != CARRY) continue;
            if (!observer.equals(site.elected)) continue;
            var bits = BitSet.valueOf(arrival.seats());
            if (bits.length() <= site.members.length) {
                if (site.phase == CARRY) {
                    bits.and(site.chasing);
                }
                else for (int rank = bits.nextSetBit(0); rank >= 0; rank = bits.nextSetBit(rank + 1)) {
                    if (site.members[rank] < 0) bits.clear(rank);
                }
                site.report = bits;
            }
            break;
        }
    }

    void dead(int member, StormMemberRegistry reserved) {
        for (FormationTask site : active) if (site.members != null) for (int rank = 0; rank < site.members.length; rank++) {
            if (site.members[rank] != member) continue;
            site.vacate(rank, reserved);
            return;
        }
    }

    // Replace a slow observer's outstanding delta chain with the current complete roster.
    Frame currentRoster(StormIdentity identity, int id) {
        for (FormationTask site : active) if (site.id == id && site.members != null && site.phase == CARRY)
            return site.frame(identity, site.phase, site.center(), 0, false);
        return null;
    }

    void snapshot(StormIdentity identity, Consumer<Frame> send) {
        wells.snapshot(identity, send);
        for (FormationTask site : active) if (site.members != null) send.accept(site.frame(identity, site.phase, site.center(), 0, true));
    }

    private void search(Vec3 center) {
        resolveReplay();
        if (replay == null) return;
        if (scan != null) {
            if (!scan.isDone()) return;
            if (!scan.isCompletedExceptionally()) cache.putAll(scan.join());
            scan = null;
            while (cache.size() > CACHE_SIZE) cache.pollFirstEntry();
        }
        int radius = StormGeodeSeed.RANGE + replay.margin();
        int x0 = Mth.floor(center.x - radius) >> 4, x1 = Mth.floor(center.x + radius) >> 4;
        int z0 = Mth.floor(center.z - radius) >> 4, z1 = Mth.floor(center.z + radius) >> 4;
        var missing = new ArrayList<ChunkPos>();
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) {
            long key = ChunkPos.asLong(x, z);
            if (!cache.containsKey(key)) missing.add(new ChunkPos(x, z));
            else cache.get(key);
        }
        if (missing.isEmpty()) return;
        var worker = replay;
        scan = CompletableFuture.supplyAsync(() -> {
            var results = new HashMap<Long, StormGeodeSeed.Candidate>();
            for (ChunkPos pos : missing) results.put(pos.toLong(), worker.candidate(pos));
            return results;
        }, WORKERS);
    }

    private void resolveReplay() {
        if (resolved) return;
        replay = StormGeodeSeed.forLevel(level);
        resolved = true;
    }

    private long lastRestore = Long.MIN_VALUE;

    private void recoverMove() {
        var saved = data();
        StormSableBodies.reconcile(level, saved);
        for (var entry : saved.bodies.entrySet()) {
            if (!entry.getValue().dimension().equals(level.dimension().location())) continue;
            var body = StormSableBodies.find(level, entry.getKey());
            if (body != null && !body.assembling && body.data().contains(TrialAssembly.MOVING)) {
                returning = new TrialAssembly(body, null);
                return;
            }
        }
    }

    // Before outer flights and attack draws reserve members. Late Sable loads
    // also go through the periodic reconciliation below.
    void resumeFlights(AllayStormData storm, Vec3 center, StormMemberRegistry reserved, IntSupplier ids, Consumer<Frame> send) {
        resumeFlights(storm,center,reserved,ids,send,(member,point,margin)->{});
    }

    void resumeFlights(AllayStormData storm, Vec3 center, StormMemberRegistry reserved, IntSupplier ids, Consumer<Frame> send,
                       StormMemberReturns.Release release) {
        long now = level.getGameTime();
        if (lastRestore == now || (lastRestore != Long.MIN_VALUE && now % 20 != 0)) return;
        if (!available()) return;
        boolean recruiting = now % 20 == 0 && storm.aliveCount() >= StormAttackKind.GEODE.minMembers();
        wells.begin(StormIdentity.of(level, storm), storm.active);
        restore(center, now, ids, recruiting, storm, reserved, send, release);
    }

    private void restore(Vec3 center, long now, IntSupplier ids, boolean recruiting,
                         AllayStormData storm, StormMemberRegistry reserved, Consumer<Frame> send, StormMemberReturns.Release release) {
        lastRestore = now;
        var saved = data();
        StormSableBodies.reconcile(level, saved);
        if (inventory != null) inventory.receipts().values().removeIf(id -> !saved.bodies.containsKey(id));
        var inUse = new HashSet<UUID>();
        for (FormationTask site : active) if (site.body != null) inUse.add(site.body.id());
        for (var entry : List.copyOf(saved.bodies.entrySet())) {
            if (inUse.contains(entry.getKey()) || !entry.getValue().dimension().equals(level.dimension().location())) continue;
            var body = StormSableBodies.find(level, entry.getKey());
            if (body == null) continue;
            var tag = body.data();
            if (tag.isEmpty()) continue;
            if (tag.getBoolean("ImpactRetired")) {
                if (body.impact == null && !settled.containsKey(body.id())) {
                    body.retain(false);
                    settled.put(body.id(),now);
                }
                continue;
            }
            var round = Round.read(tag);
            if (round == Round.QUARRY && (body.armed || body.control != null || body.impact != null)) continue;
            if (round == Round.CHAMBER) {
                if (body.assembling || body.control != null) continue;
                // No sphere receipts, no natural geode recruitment, no impact controller.
                if (tag.contains(TrialAssembly.MOVING)) {
                    if (returning == null) returning = new TrialAssembly(body, null);
                    continue;
                }
                if (!tag.contains(StormBodyFlight.KEY)) { body.retain(false); continue; }
                var identity = StormIdentity.of(level, storm);
                var flight = TrialExcavation.eligible(storm, true) && !hasChamber()
                        ? StormBodyFlight.load(tag.getCompound(StormBodyFlight.KEY), identity.epoch()) : null;
                if (flight != null && Double.isFinite(tag.getDouble("Axis"))) {
                    closeTrial(false);
                    var site = new TrialChamberTask(ids.getAsInt(), entry.getValue().origin(), body.position());
                    site.body = body;
                    site.gridId = site.id;
                    site.grid = StormProjectedShaft.load(tag.getCompound(StormBodyFlight.KEY));
                    if (site.grid != null) wells.track(site.gridId, site.grid, site.grid.mouth);
                    site.transport = new TrialMotion(tag.getDouble("Axis"), tag.getLong("Flip"));
                    site.resume(flight, storm, center, identity, reserved, send, site::physics);
                    active.add(site);
                } else {
                    tag.remove(StormBodyFlight.KEY);
                    body.retain(false);
                }
                continue;
            }
            if (round != Round.NATURAL && inventory != null && storm.active
                    && !inventory.reconcile(tag.getCompound("Build"),body.id(),StormIdentity.of(level,storm).epoch())) {
                body.remove();
                saved.remove(entry.getKey());
                continue;
            }
            long expires = tag.getLong("FlightUntil");
            // A previous server's transient mask must never become an unrestricted crater.
            if (round == Round.QUARRY) {
                tag.remove("FlightUntil");
                tag.remove("PendingImpulse");
                body.armed = false;
                body.retain(false);
                continue;
            }
            if (expires > now) {
                // A loaded flight or its queued impact already has a controller.
                if (body.armed || body.impact != null) continue;
                ProjectileTask site;
                if (round == Round.NATURAL) {
                    site = recoveredGeode(entry.getValue().origin(), body, tag, ids);
                    body.armed = true;
                } else {
                    var sphere = new SphereAssemblyTask(ids.getAsInt(), entry.getValue().origin(), body.position());
                    sphere.body = body;
                    sphere.round = round;
                    sphere.radius = 4.5;
                    if (round == Round.MOUNTAIN) sphere.mountain = BlockPos.of(tag.getLong("Mountain"));
                    sphere.armSphere();
                    site = sphere;
                }
                site.phase = LAUNCH;
                site.launched = expires - FLIGHT_TIMEOUT;
                active.add(site);
                continue;
            }
            if (expires != 0) {
                tag.remove("FlightUntil");
                body.persist(tag);
                body.retain(false);
            }
            if (round != Round.NATURAL) continue;
            if (tag.contains(StormBodyFlight.KEY)) {
                if (body.control != null || body.impact != null) continue;
                var identity = StormIdentity.of(level, storm);
                var flight = storm.active ? StormBodyFlight.load(tag.getCompound(StormBodyFlight.KEY), identity.epoch()) : null;
                if (flight != null) {
                    var site = recoveredGeode(entry.getValue().origin(), body, tag, ids);
                    site.orbit = flight.orbit();
                    site.lastOrbitReadyTick = tag.getCompound(StormBodyFlight.KEY).getLong("LastReady");
                    site.resume(flight, storm, center, identity, reserved, send, site::physics);
                    active.add(site);
                    continue;
                }
                tag.remove(StormBodyFlight.KEY);
                body.persist(tag);
                body.retain(false);
            }
            if (!recruiting) continue;
            if (body.velocity().lengthSqr() > .04 || !body.onTerrain()) {
                settled.remove(body.id());
                continue;
            }
            if (!StormGeodeSeed.inRange(body.position(), center)
                    || now - settled.computeIfAbsent(body.id(), unused -> now) < 200
                    || cooldown.getOrDefault(entry.getValue().origin().asLong(), 0L) > now) continue;
            active.add(recoveredGeode(entry.getValue().origin(), body, tag, ids));
        }
    }

    private GeodeAttackTask recoveredGeode(BlockPos origin, StormSableBodies.Body body, CompoundTag tag, IntSupplier ids) {
        long[] positions = tag.getLongArray("Shape");
        byte[] groups = tag.getByteArray("Groups");
        var shape = new Long2ByteOpenHashMap(Math.min(positions.length, groups.length));
        for (int i = 0; i < positions.length && i < groups.length; i++) shape.put(positions[i], groups[i]);
        var site = new GeodeAttackTask(ids.getAsInt(), origin, body.position(), shape, tag.getIntArray("Baseline"), LongSet.of());
        site.body = body;
        return site;
    }

    private void openSites(Vec3 center, long now, IntSupplier ids) {
        var saved = data();
        int free = freeSlots();
        if (free <= 0) return;
        var present = new HashSet<Long>();
        for (FormationTask site : active) present.add(site.origin.asLong());
        for (var record : saved.bodies.values())
            if (record.dimension().equals(level.dimension().location())) present.add(record.origin().asLong());
        var choices = new ArrayList<StormGeodeSeed.Candidate>();
        for (var candidate : cache.values())
            if (candidate != null && StormGeodeSeed.inRange(candidate.center(), center)
                    && !present.contains(candidate.origin().asLong())
                    && cooldown.getOrDefault(candidate.origin().asLong(), 0L) <= now) choices.add(candidate);
        var infos = new IdentityHashMap<StormGeodeSeed.Candidate, GeodeInfo>();
        for (var candidate : choices) infos.put(candidate, geodeInfo(candidate));
        // Upper-first: admit the highest structure in a vertical stack before lower ones.
        choices.sort(Comparator.<StormGeodeSeed.Candidate>comparingInt(candidate -> -infos.get(candidate).topY())
                .thenComparingDouble(candidate -> StormGeodeSeed.horizontalDistanceSquared(candidate.center(), center)));
        int remaining = free;
        for (var candidate : choices) {
            if (remaining <= 0) break;
            if (occludedByUpper(candidate, infos.get(candidate))) continue;
            if (admit(candidate, ids.getAsInt(), now)) remaining--;
        }
        if (cooldown.size() > CACHE_SIZE) cooldown.entrySet().removeIf(entry -> entry.getValue() <= now);
    }

    static GeodeInfo geodeInfo(StormGeodeSeed.Candidate candidate) {
        int top = Integer.MIN_VALUE, minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        double extent = 0;
        double cx = candidate.center().x, cz = candidate.center().z;
        for (long key : candidate.shape().keySet()) {
            int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
            if (y > top) top = y;
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
            double dx = x + .5 - cx, dz = z + .5 - cz;
            double d2 = dx * dx + dz * dz;
            if (d2 > extent) extent = d2;
        }
        return new GeodeInfo(cx, cz, top == Integer.MIN_VALUE ? (int) Math.floor(candidate.center().y) : top,
                Math.sqrt(extent), minX, maxX, minZ, maxZ);
    }

    static boolean cellsInCylinder(LongSet cells, double x, double z, double radius, int minY) {
        double r2 = radius * radius;
        for (long key : cells) {
            var pos = BlockPos.of(key);
            if (pos.getY() < minY) continue;
            double dx = pos.getX() + .5 - x, dz = pos.getZ() + .5 - z;
            if (dx * dx + dz * dz <= r2) return true;
        }
        return false;
    }

    private static boolean bboxIntersects(double minX, double maxX, double minZ, double maxZ,
                                          double x, double z, double radius) {
        return maxX >= x - radius && minX <= x + radius && maxZ >= z - radius && minZ <= z + radius;
    }

    private boolean occludedByUpper(StormGeodeSeed.Candidate candidate, GeodeInfo info) {
        int floorY = (int) Math.floor(candidate.center().y);
        double radius = info.extent + 1;
        for (var site : active) {
            if (!(site instanceof GeodeAttackTask other) || other.body != null) continue;
            if (other.shapeMaxY <= info.topY) continue;
            if (!bboxIntersects(other.minX, other.maxX, other.minZ, other.maxZ, info.x, info.z, radius)) continue;
            if (cellsInCylinder(other.shape.keySet(), info.x, info.z, radius, floorY)) return true;
        }
        return trial != null && trial.quarry != null && trial.top() > info.topY
                && trial.occludesCylinder(info.x, info.z, radius, floorY);
    }

    private boolean occludedByUpper(GeodeAttackTask geode) {
        if (geode.body != null) return false;
        int floorY = (int) Math.floor(geode.naturalCenter.y);
        double radius = geode.extent + 1;
        for (var site : active) {
            if (site == geode || !(site instanceof GeodeAttackTask other) || other.body != null) continue;
            if (other.shapeMaxY <= geode.shapeMaxY) continue;
            if (!bboxIntersects(other.minX, other.maxX, other.minZ, other.maxZ,
                    geode.naturalCenter.x, geode.naturalCenter.z, radius)) continue;
            if (cellsInCylinder(other.shape.keySet(), geode.naturalCenter.x, geode.naturalCenter.z, radius, floorY)) return true;
        }
        return trial != null && trial.quarry != null && trial.top() > geode.shapeMaxY
                && trial.occludesCylinder(geode.naturalCenter.x, geode.naturalCenter.z, radius, floorY);
    }

    private boolean occludedByUpperGeode(TrialExcavation excavation, Vec3 center, long now) {
        int top = excavation.top();
        for (var site : active) {
            if (!(site instanceof GeodeAttackTask geode) || geode.body != null) continue;
            if (geode.shapeMaxY <= top) continue;
            if (!excavation.intersects(geode.minX, geode.maxX, geode.minZ, geode.maxZ)) continue;
            for (long key : geode.shape.keySet())
                if (excavation.occludesCell(BlockPos.of(key))) return true;
        }
        if (now - trialUpperCheck < 10) return trialUpperCached;
        trialUpperCheck = now;
        boolean found = false;
        for (var candidate : cache.values()) {
            if (candidate == null || !StormGeodeSeed.inRange(candidate.center(), center)) continue;
            var info = geodeInfo(candidate);
            if (info.topY <= top) continue;
            if (!candidateOccludesTrial(candidate, excavation)) continue;
            found = true;
            break;
        }
        trialUpperCached = found;
        return found;
    }

    private boolean candidateOccludesTrial(StormGeodeSeed.Candidate candidate, TrialExcavation excavation) {
        boolean overlaps = false;
        for (long key : candidate.shape().keySet())
            if (excavation.occludesCell(BlockPos.of(key))) { overlaps = true; break; }
        if (!overlaps) return false;
        // A candidate whose blocks are already gone or damaged must not block the chamber.
        int[] actual = new int[4];
        for (var entry : candidate.shape().long2ByteEntrySet()) {
            var pos = BlockPos.of(entry.getLongKey());
            if (!level.hasChunkAt(pos)) return false;
            byte material = StormGeodeSeed.material(level.getBlockState(pos));
            if (material == entry.getByteValue()) actual[material]++;
        }
        return StormGeodeSeed.complete(candidate.counts(), actual);
    }

    private boolean trialOccludes(GeodeAttackTask geode) {
        return trial != null && trial.quarry != null && trial.top() > geode.shapeMaxY
                && trial.occludesCylinder(geode.naturalCenter.x, geode.naturalCenter.z, geode.extent + 1,
                        (int) Math.floor(geode.naturalCenter.y));
    }

    boolean admit(StormGeodeSeed.Candidate candidate, int id, long now) {
        if (freeSlots() == 0) return false;
        var footprint = new LongOpenHashSet(candidate.shape().keySet());
        footprint.addAll(candidate.interior());
        FormationTask site = new GeodeAttackTask(id, candidate.origin(), candidate.center(), candidate.shape(), candidate.counts(), footprint);
        active.add(site);
        site.reservation = true;
        work().reserved++;
        return true;
    }

    private boolean naturalBlock(BlockPos pos) {
        var state = level.getBlockState(pos);
        if (StormGeodeSeed.crystal(state)) return true;
        if (StormGeodeSeed.material(state) == 0) return false;
        for (var candidate : cache.values()) if (candidate != null && candidate.shape().containsKey(pos.asLong())) return true;
        return false;
    }

    /** Only launched rigid bodies can arm impact callbacks. */
    private abstract class ProjectileTask extends FormationTask {
        UUID target;
        long launched;
        boolean fired;
        ProjectileTask(int id, BlockPos origin, Vec3 center) { super(id, origin, center); }
        abstract int amethystCount();
        TrialExcavation.Strike strike() { return null; }

        @Override final boolean step(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        StormMemberRegistry reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send) {
            if (phase == LAUNCH) {
                if (fired) {
                    fired = false;
                    releaseCrew(reserved, release);
                    send.accept(frame(identity, LAUNCH, center(), 0, false));
                }
                if (body.impact != null && !finishing) impact(identity, send);
                return finishing || now - launched <= FLIGHT_TIMEOUT;
            }
            if (phase == CARRY && body.impact != null) {
                phase = IMPACT;
                send.accept(frame(identity, END, center(), 0, false));
                impact(identity, send);
                releaseCrew(reserved, release);
                return true;
            }
            return prepare(storm, stormCenter, observers, now, identity, reserved, release, rings, ids, send);
        }

        abstract boolean prepare(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        StormMemberRegistry reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send);
        private void impact(StormIdentity identity, Consumer<Frame> send) {
            finishing = true;
            var retired = body.data();
            retired.remove(StormBodyFlight.KEY);
            retired.remove("FlightUntil");
            retired.putBoolean("ImpactRetired",true);
            body.persist(retired);
            body.armed = false;
            var landing = body.impact;
            body.control = null;
            var measure = body.measure();
            var blocks = body.blocks(true, measure);
            int amethyst = amethystCount();
            float power = StormGeodeSeed.power(amethyst);
            var profile = measure.profile(level, body.scale(), landing, power);
            long seed = java.util.concurrent.ThreadLocalRandom.current().nextLong();
            var ejecta = new GeodeEjecta(profile, body.id(), landing, body.position(), body.velocity(),
                    body.angularVelocity(), body::transform, seed);
            var impact = new StormBlast.BodyPlan(blocks, seed, this::finishImpactBody, () -> {
                send.accept(frame(identity, IMPACT, landing, power, false).impact(profile));
                finishing = false;
                closed = true;
            }, round == Round.NATURAL, body::owns, ejecta);
            var strike = strike();
            boolean[] accepted = new boolean[1];
            var commit = StormBlast.impactNow(level, landing, profile,
                    pos -> (strike == null || strike.permits(pos))
                            && !StormSableBodies.inPlot(level, pos) && (strike != null || !naturalBlock(pos)), impact, result -> {
                        accepted[0] = result.accepted();
                        if (closed) return;
                        if (body.removed()) forgetImpactBody();
                        finishing = false;
                        closed = true;
                    });
            if (round == Round.MOUNTAIN) spheres.carving = commit;
            if (strike != null) strike.submitted(commit, accepted[0], landing);
            if (accepted[0]) impactBodyHandled = true;
        }

        private void finishImpactBody() {
            if (body.removed() || body.blocks(true).isEmpty()) {
                forgetImpactBody();
            } else {
                settleBody();
            }
            impactBodyHandled = true;
        }

        private void forgetImpactBody() {
            if (!body.removed()) body.remove();
            else body.forget();
            data().remove(body.id());
        }

    }

    private final class GeodeAttackTask extends ProjectileTask {
        final int shapeMaxY, minX, maxX, minZ, maxZ;
        final double extent;
        GeodeAttackTask(int id, BlockPos origin, Vec3 center, Long2ByteOpenHashMap shape, int[] baseline, LongSet footprint) {
            super(id, origin, center);
            this.shaftId = id;
            this.shape = shape;
            this.baseline = baseline;
            this.footprint = footprint;
            int top = Integer.MIN_VALUE, lx = Integer.MAX_VALUE, hx = Integer.MIN_VALUE;
            int lz = Integer.MAX_VALUE, hz = Integer.MIN_VALUE;
            double extentSqr = 0;
            for (long key : shape.keySet()) {
                int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
                if (y > top) top = y;
                if (x < lx) lx = x;
                if (x > hx) hx = x;
                if (z < lz) lz = z;
                if (z > hz) hz = z;
                double dx = x + .5 - center.x, dz = z + .5 - center.z;
                double d2 = dx * dx + dz * dz;
                if (d2 > extentSqr) extentSqr = d2;
            }
            this.shapeMaxY = top == Integer.MIN_VALUE ? (int) Math.floor(center.y) : top;
            this.minX = lx;
            this.maxX = hx;
            this.minZ = lz;
            this.maxZ = hz;
            this.extent = Math.sqrt(extentSqr);
        }

        @Override Formation formation() { return Formation.CIRCULAR; }
        @Override boolean inRange(Vec3 center) {
            return phase > GATHER || excavated || StormGeodeSeed.inRange(center(), center);
        }
        @Override void dispose(boolean unloading) {
            cancelPlanning();
            if (unloading || !refilling) closeTickets();
            if (!unloading) cooldown.put(origin.asLong(), level.getGameTime() + 200);
        }

        @Override int amethystCount() {
            int count = 0;
            for (long key : shape.keySet()) {
                if (StormGeodeSeed.material(level.getBlockState(plotPos(BlockPos.of(key)))) != 3) continue;
                if (++count == StormGeodeSeed.MAX_POWER_BLOCKS) break;
            }
            return count;
        }

        boolean canFire() {
            return round == Round.NATURAL && phase==CARRY && orbitReady && target==null && body.impact==null && !body.removed();
        }

        final int shaftId; // Crew replacements can change id without moving the shaft.
        final Long2ByteOpenHashMap shape;
        final LongSet footprint;
        final int[] baseline;
        final UUID ticket = UUID.randomUUID();
        final Set<ChunkPos> tickets = new HashSet<>();
        final LongOpenHashSet inFlight = new LongOpenHashSet(), blocked = new LongOpenHashSet();
        CrewLayout crew;
        CompletableFuture<List<CarrySeat>> surfaceTask;
        CompletableFuture<List<List<Integer>>> routeTask;
        AABB routeBounds;
        int routeRevision, calculatedRevision;
        StormGeodeMotion.Orbit orbit;
        long lastOrbitReadyTick = -1;
        long nextCheck, excavatedAt;

        @Override StormGeodeMotion.Orbit savedOrbit() { return orbit; }
        @Override void saveTask(CompoundTag flight) { flight.putLong("LastReady", lastOrbitReadyTick); }
        boolean verified, excavated, orbitReady, crewDirty, refilling, waitingForCrew;
        @Override boolean prepare(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        StormMemberRegistry reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send) {
            if (phase == 0) return excavate(storm, now, identity, reserved, rings, send);
            if (phase == GATHER || phase == CARRY) elect(observers);
            if (phase == GATHER) {
                if (now - gatherStarted > GATHER_TIMEOUT) return false;
                if (waitingForCrew) {
                    int available = StormAttackMembers.available(storm.count, storm.dead, reserved.mask());
                    if (observers.isEmpty() ? available < seats.size() : !crewReady(available, reachable.cardinality()))
                        return true;
                    if (!loadShaft(true)) return true;
                    routeRevision++;
                    waitingForCrew = false;
                }
                if (surfaceTask != null && !surfaceTask.isDone()) return true;
                var latest = crewDirty ? crewLayout() : crew;
                if (latest.blocks().isEmpty()) return false;
                crewDirty = false;
                if (!latest.equals(crew)) {
                    planSeats(latest);
                    return true;
                }
                if (surfaceTask != null) {
                    if (surfaceTask.isCompletedExceptionally()) return false;
                    var updated = surfaceTask.join();
                    surfaceTask = null;
                    if (!updated.equals(seats)) {
                        send.accept(frame(identity, END, center(), 0, false));
                        releaseCrew(reserved, release);
                        id = ids.getAsInt();
                        seats = updated;
                        excavatedAt = now;
                        phase = 0;
                        return true;
                    }
                }
                if (!obstacles().isEmpty()) return false;
                if (observers.isEmpty()) {
                    fillUnobserved(storm, reserved);
                    if (occupied.cardinality() != seats.size()) return true;
                } else {
                    if (!prepareRoutes(reserved)) return true;
                    if (rosterDirty && Arrays.stream(members).noneMatch(member -> member >= 0)
                            && !crewReady(StormAttackMembers.available(storm.count, storm.dead, reserved.mask()), reachable.cardinality())) {
                        closeTickets();
                        waitingForCrew = true;
                        return true;
                    }
                    fillGather(storm, reserved, now);
                    publishRoster(identity, send);
                    var reported = StormArrival.live(report, reachable, members, storm.dead);
                    if (!crewReady(reported.cardinality(), reachable.cardinality())) return true;
                    for (int rank = 0; rank < members.length; rank++) {
                        if (members[rank] < 0) continue;
                        if (reported.get(rank)) occupied.set(rank);
                        else vacate(rank, reserved);
                    }
                }
                if (body == null) {
                    body = StormSableBodies.assemble(level, origin, latest.blocks());
                    data().add(body.id(), level.dimension().location(), origin);
                    saveBody(0);
                    releaseReservation();
                    refilling = StormBlast.refillGeode(level, footprint, () -> {
                        refilling = false;
                        if (phase >= CARRY || closed) closeTickets();
                    });
                }
                body.retain(true);
                motionStarted = now;
                phase = LIFT;
                body.ignoreStaticTerrain(true);
                body.control = this::physics;
                rosterDirty = true;
                publishRoster(identity, send);
                return true;
            }
            if (phase == LIFT && observers.isEmpty()) fillUnobserved(storm, reserved);
            publishRoster(identity, send);
            if (phase == LIFT) {
                if (!clearOfMouth(body.bounds().minY, approach.y)) {
                    return now - motionStarted <= LIFT_TIMEOUT;
                }
                if (!body.ignoreStaticTerrain(false)) return false;
                if (!refilling) closeTickets();
                var random = new SplittableRandom(origin.asLong() ^ storm.stormSeed);
                double orbitRadius = stormRadius + radius + 8 + 24 * random.nextDouble();
                double inclination = Math.toRadians(4 + 10 * random.nextDouble());
                double node = 2 * Math.PI * random.nextDouble();
                Vec3 delta = center().subtract(stormCenter);
                double projectedX = delta.x * Math.cos(node) + delta.z * Math.sin(node);
                double projectedZ = delta.z * Math.cos(node) - delta.x * Math.sin(node);
                orbit = new StormGeodeMotion.Orbit(orbitRadius, inclination, node,
                        Math.atan2(projectedZ / Math.cos(inclination), projectedX),
                        Math.signum(AllayStormData.vortexOmega(stormRadius, storm.stormSeed)));
                motionStarted = now;
                phase = CARRY;
                elect(observers);
                body.armed = true;
                for (int rank = 0; rank < members.length; rank++) if (members[rank] < 0) vacancies.addLast(rank);
                rosterDirty = true;
                publishRoster(identity, send);
            }
            if (observers.isEmpty()) fillUnobserved(storm, reserved);
            else fillCarry(storm, reserved, now, identity, send);
            publishRoster(identity, send);
            if (orbitReady) {
                if (lastOrbitReadyTick < 0 || now % 20 == 0)
                    body.data().getCompound(StormBodyFlight.KEY).putLong("LastReady", now);
                lastOrbitReadyTick = now;
            }
            return !orbitExpired(now, motionStarted, lastOrbitReadyTick);
        }


        private boolean excavate(AllayStormData storm, long now, StormIdentity identity,
                                 StormMemberRegistry reserved, StormRings rings, Consumer<Frame> send) {
            if (excavated && now - excavatedAt > GATHER_TIMEOUT) return false;
            if (now < nextCheck || shape.isEmpty()) return true;
            nextCheck = now + 4;
            if (shaft == null && !defineShaft()) return false;
            int available = StormAttackMembers.available(storm.count, storm.dead, reserved.mask());
            // A completed shaft can reload for its carrying crew without allocating a drill ring.
            if (!loadShaft(seats != null || rings.drillCapacity() > 0 && available >= StormRingGeometry.MEMBERS)) return true;
            if (!verified) {
                if (body == null && replay != null && !level.getBiome(origin).value().getGenerationSettings().hasFeature(replay.feature))
                    return false;
                List<BlockPos> blocks = liveBlocks();
                if (blocks.isEmpty()) return false;
                verified = true;
            }
            var obstacles = obstacles();
            if (!obstacles.isEmpty() || !inFlight.isEmpty()) {
                if (obstacles.stream().anyMatch(pos -> blocked.contains(pos.asLong()))) return false;
                drillRetry.long2LongEntrySet().removeIf(entry -> entry.getLongValue() <= now);
                for (BlockPos block : obstacles) {
                    if (inFlight.contains(block.asLong()) || drillRetry.containsKey(block.asLong())) continue;
                    inFlight.add(block.asLong());
                    rings.drill(new StormRingDrill(id, block, approach, shaftRadius,
                            () -> !closed && phase == 0 && !tickets.isEmpty(),
                            this::canDrill, result -> {
                                inFlight.remove(block.asLong());
                                if (result == null) drillRetry.put(block.asLong(), level.getGameTime() + 20);
                                else if (!result.accepted() && !level.getBlockState(block).getCollisionShape(level, block).isEmpty())
                                    blocked.add(block.asLong());
                                else {
                                    for (BlockPos removed : result.removed()) terrainChanged(removed);
                                    dirtyColumns.add(BlockPos.asLong(block.getX(), 0, block.getZ()));
                                    if (result.removed().isEmpty()) drillRetry.put(block.asLong(), level.getGameTime() + 20);
                                }
                            }, drillOrder));
                }
                return true;
            }
            if (!excavated) {
                excavated = true;
                excavatedAt = now;
            }
            if (seats == null) {
                if (surfaceTask == null) {
                    var layout = crewLayout();
                    if (layout.blocks().isEmpty()) return false;
                    planSeats(layout);
                    return true;
                }
                if (!surfaceTask.isDone()) return true;
                if (surfaceTask.isCompletedExceptionally()) return false;
                seats = surfaceTask.join();
                surfaceTask = null;
            }
            if (seats.isEmpty() || seats.size() > MAX_SEATS) return false;
            beginGather(now);
            publishRoster(identity, send);
            return true;
        }

        private CrewLayout crewLayout() {
            var blocks = new ArrayList<>(liveBlocks());
            blocks.sort(Comparator.naturalOrder());
            var basalt = blocks.stream().filter(pos -> level.getBlockState(pos).is(Blocks.SMOOTH_BASALT)).toList();
            return new CrewLayout(List.copyOf(blocks), basalt);
        }

        private void planSeats(CrewLayout layout) {
            crew = layout;
            BlockPos anchor = anchor();
            surfaceTask = CompletableFuture.supplyAsync(() -> surface(layout.blocks(), layout.basalt(), anchor), WORKERS);
        }

        private boolean prepareRoutes(StormMemberRegistry reserved) {
            if (routes != null && calculatedRevision == routeRevision) return true;
            if (routeTask != null) {
                if (!routeTask.isDone()) return false;
                if (calculatedRevision == routeRevision && !routeTask.isCompletedExceptionally()) {
                    var previous = routes;
                    routes = routeTask.join();
                    routeTask = null;
                    reachable.clear();
                    for (int rank = 0; rank < routes.size(); rank++) {
                        if (routes.get(rank) != null) {
                            reachable.set(rank);
                            if (members[rank] >= 0 && (previous == null || !Objects.equals(previous.get(rank), routes.get(rank)))) {
                                generations[rank]++;
                                report.clear(rank);
                                rosterDirty = true;
                            }
                        } else if (members[rank] >= 0) vacate(rank, reserved);
                    }
                    if (previous == null) rosterDirty = true;
                    return true;
                }
                routeTask = null;
            }
            if (shaftChunks.stream().anyMatch(chunk -> level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null))
                return false;
            var worldSeats = seats.stream().map(seat -> {
                Vec3 local = Vec3.atLowerCornerOf(anchor()).add(seat.local());
                return body == null ? local : body.transform(local);
            }).toList();
            double lowest = worldSeats.stream().mapToDouble(point -> point.y).min().orElse(approach.y);
            double highest = worldSeats.stream().mapToDouble(point -> point.y).max().orElse(approach.y);
            var bounds = new AABB(shaft.x - shaftRadius, Math.min(lowest, approach.y) - 1, shaft.z - shaftRadius,
                    shaft.x + shaftRadius, Math.max(highest, approach.y) + 1, shaft.z + shaftRadius);
            routeBounds = bounds.inflate(1);
            var snapshot = new StormRingNavigation.Terrain(level, routeBounds);
            List<AABB> shell = body == null ? List.of() : crew.blocks().stream().map(this::worldBlockBounds).toList();
            Vec3 center = shaft;
            double radius = shaftRadius, mouth = approach.y;
            BlockPos routeAnchor = BlockPos.containing(approach);
            calculatedRevision = routeRevision;
            routeTask = CompletableFuture.supplyAsync(() -> {
                var navigation = new StormGeodeApproach(box -> snapshot.clearVoxels(box)
                        && shell.stream().noneMatch(box::intersects), bounds, center, radius, mouth, routeAnchor);
                return worldSeats.stream().map(navigation::route).toList();
            }, WORKERS);
            return false;
        }

        private AABB worldBlockBounds(BlockPos block) {
            Vec3 min = new Vec3(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY);
            Vec3 max = new Vec3(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY);
            for (int corner = 0; corner < 8; corner++) {
                Vec3 p = body.transform(new Vec3(block.getX() + (corner & 1), block.getY() + (corner >> 1 & 1),
                        block.getZ() + (corner >> 2)));
                min = new Vec3(Math.min(min.x, p.x), Math.min(min.y, p.y), Math.min(min.z, p.z));
                max = new Vec3(Math.max(max.x, p.x), Math.max(max.y, p.y), Math.max(max.z, p.z));
            }
            return new AABB(min, max);
        }

        void physics(StormSableBodies.Step step) {
            if (closed || body.impact != null || phase == LAUNCH) return;
            Vec3 at = body.position();
            Vec3 velocity = body.velocity();
            Vec3 goal;
            Vec3 reference = Vec3.ZERO;
            if (phase == LIFT) {
                goal = new Vec3(shaft.x, approach.y + at.y - body.bounds().minY + 3, shaft.z);
            } else {
                double elapsed = (level.getGameTime() - motionStarted) / 20d;
                Vec3 offset = orbit.offset(elapsed);
                goal = stormCenter.add(offset);
                goal = new Vec3(goal.x, Math.max(approach.y + radius + 3,
                        Math.min(level.getMaxBuildHeight() + 48, goal.y)), goal.z);
                reference = orbit.offset(elapsed + step.dt).subtract(offset).scale(1 / step.dt);
                orbitReady = withinOrbit(at, goal);
                if (target != null) {
                    var player = level.getPlayerByUUID(target);
                    target = null;
                    if (orbitReady && player instanceof ServerPlayer serverPlayer && serverPlayer.isAlive()
                            && !serverPlayer.isSpectator() && level.canSeeSky(serverPlayer.blockPosition())
                            && launch(step, serverPlayer, at, velocity)) return;
                }
            }
            var desired = StormGeodeMotion.cap(goal.subtract(at).scale(1.4).add(reference), phase == CARRY ? 13 : 7);
            Vec3 correction = StormGeodeMotion.cap(desired.subtract(velocity).scale(3.25), 27);
            step.impulse(correction.subtract(step.gravity).scale(step.dt));
        }

        private boolean launch(StormSableBodies.Step step, ServerPlayer player, Vec3 at, Vec3 currentVelocity) {
            Vec3 feet = player.position();
            if (!StormAttackKind.GEODE.withinRange(feet.x, feet.z, stormCenter.x, stormCenter.z, stormCount))
                return false;
            var bounds = body.bounds();
            var aim = feet.add(0, Math.max(1, at.y - bounds.minY + .25), 0);
            var terrain = new StormBallistics(level, at, bounds, feet, FLIGHT_TIMEOUT / 20.0);
            var shot = StormBallistics.select(at, aim, feet, step.gravity, step.drag, step.dt, terrain::firstContact);
            if (shot == null) return false;
            phase = LAUNCH;
            launched = level.getGameTime();
            body.control = null;
            step.impulse(shot.velocity().subtract(currentVelocity));
            saveBody(launched + FLIGHT_TIMEOUT);
            fired = true;
            stats.count(StormAttackStats.Reason.LAUNCHED);
            return true;
        }

        private boolean defineShaft() {
            shaft = center();
            double extent = 0, height = Double.NEGATIVE_INFINITY, low = Double.POSITIVE_INFINITY;
            Iterable<BlockPos> blocks = body == null ? () -> footprint.longStream().mapToObj(BlockPos::of).iterator()
                    : body.blocks();
            for (BlockPos pos : blocks) {
                Vec3 at = body == null ? Vec3.atCenterOf(pos) : body.transform(Vec3.atCenterOf(pos));
                if (body != null || shape.containsKey(pos.asLong()))
                    extent = Math.max(extent, Math.hypot(at.x - shaft.x, at.z - shaft.z));
                height = Math.max(height, at.y);
                low = Math.min(low, at.y);
                if (body == null) {
                    var column = shaftVolume.column(pos.getX(), pos.getZ());
                    column.roof = Math.max(column.roof, pos.getY());
                }
            }
            if (!Double.isFinite(height)) return false;
            shaftRadius = extent + 1;
            radius = Math.hypot(extent + 1, Math.max(height - shaft.y, shaft.y - low) + 1);
            approach = new Vec3(shaft.x, height + 1.5, shaft.z);
            return true;
        }

        private final ExcavationVolume shaftVolume = new ExcavationVolume();
        private final LongOpenHashSet dirtyColumns = new LongOpenHashSet();
        private Set<ChunkPos> shaftChunks;
        private StormDrillOrder drillOrder;
        private boolean rimReady;
        private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap drillRetry =
                new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

        private boolean loadShaft(boolean allowCold) {
            if (shaftChunks == null) {
                shaftChunks = new LinkedHashSet<>();
                drillOrder = new StormDrillOrder(shaft, shaftRadius);
                for (BlockPos column : drillOrder.columns()) {
                    var c = shaftVolume.column(column.getX(), column.getZ());
                    c.floor = Math.max(Mth.floor(shaft.y), c.roof + 1);
                    shaftChunks.add(new ChunkPos(column));
                    dirtyColumns.add(column.asLong());
                }
                for (BlockPos column : drillOrder.rim()) shaftChunks.add(new ChunkPos(column));
                if (body == null) for (long key : footprint) shaftChunks.add(new ChunkPos(BlockPos.of(key)));
            }
            if (tickets.isEmpty()) {
                if (work().tickets + shaftChunks.size() > MAX_TICKETS) return false;
                if (!allowCold) for (ChunkPos pos : shaftChunks)
                    if (level.getChunkSource().getChunkNow(pos.x, pos.z) == null) return false;
                // Terrain may have changed while a completed shaft had no tickets.
                if (rimReady) for (BlockPos column : drillOrder.columns()) dirtyColumns.add(column.asLong());
                for (ChunkPos pos : shaftChunks) {
                    tickets.add(pos);
                    work().tickets++;
                    level.getChunkSource().addRegionTicket(TICKET, pos, 0, ticket);
                }
            }
            for (ChunkPos pos : shaftChunks)
                if (level.getChunkSource().getChunkNow(pos.x, pos.z) == null) return false;
            if (rimReady) return true;
            // Keep the entrance above the shell even for a geode exposed over a cliff.
            double rim = approach.y - 1;
            for (BlockPos column : drillOrder.rim())
                rim = Math.max(rim, level.getHeight(Heightmap.Types.MOTION_BLOCKING, column.getX(), column.getZ()));
            approach = new Vec3(shaft.x, rim + 1, shaft.z);
            rimReady = true;
            return true;
        }

        private List<BlockPos> obstacles() {
            var cursor = new BlockPos.MutableBlockPos();
            var columns = dirtyColumns.iterator();
            while (columns.hasNext()) {
                long column = columns.nextLong();
                int x = BlockPos.getX(column), z = BlockPos.getZ(column);
                int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
                var c = shaftVolume.columns.get(column);
                if (c == null) continue;
                int bottom = c.floor;
                if (!c.rock.isEmpty()) shaftVolume.set(c.top(), false);
                for (int y = top; y >= bottom; y--) {
                    cursor.set(x, y, z);
                    if (!canDrill(cursor) || level.getBlockState(cursor).getCollisionShape(level, cursor).isEmpty())
                        continue;
                    shaftVolume.set(cursor, true);
                    break;
                }
            }
            dirtyColumns.clear();
            var frontier = new ArrayList<BlockPos>(shaftVolume.remaining());
            for (var c : shaftVolume.columns.values()) if (!c.rock.isEmpty()) frontier.add(c.top());
            return frontier;
        }

        private boolean horizontal(double x, double z) {
            double dx = x - shaft.x, dz = z - shaft.z;
            return dx * dx + dz * dz <= shaftRadius * shaftRadius;
        }

        private boolean inside(BlockPos pos) {
            if (pos.getY() + .5 < shaft.y || !horizontal(pos.getX() + .5, pos.getZ() + .5)) return false;
            return body != null ? pos.getY() + .5 >= body.bounds().minY
                    : shaftVolume.swept(pos);
        }

        private boolean canDrill(BlockPos pos) {
            return inside(pos) && (body != null || !footprint.contains(pos.asLong())) && !naturalBlock(pos)
                    && !StormBlast.protectedCell(level, pos);
        }

        private BlockPos anchor() { return body == null ? origin : body.plotAnchor(); }

        private BlockPos plotPos(BlockPos source) {
            return body == null ? source : anchor().offset(source.subtract(origin));
        }

        List<BlockPos> liveBlocks() {
            if (phase != LAUNCH) {
                if (baseline.length != 4) return List.of();
                int[] actual = new int[4];
                for (var voxel : shape.long2ByteEntrySet()) {
                    BlockPos pos = plotPos(BlockPos.of(voxel.getLongKey()));
                    byte material = StormGeodeSeed.material(level.getBlockState(pos));
                    if (material == voxel.getByteValue()) actual[material]++;
                }
                if (!StormGeodeSeed.complete(baseline, actual)) return List.of();
            }
            if (body != null) return body.blocks();
            var blocks = new ArrayList<BlockPos>();
            for (long key : footprint) {
                var pos = BlockPos.of(key);
                var state = level.getBlockState(pos);
                if (!state.isAir() && !state.liquid()) blocks.add(pos);
            }
            return blocks;
        }

        private void cancelPlanning() {
            if (surfaceTask != null) surfaceTask.cancel(false);
            if (routeTask != null) routeTask.cancel(false);
        }

        private void closeTickets() {
            if (tickets.isEmpty()) return;
            for (ChunkPos pos : tickets) level.getChunkSource().removeRegionTicket(TICKET, pos, 0, ticket);
            work().tickets -= tickets.size();
            tickets.clear();
        }

        @Override void saveShape(CompoundTag tag) {
            if (!tag.contains("Shape")) {
                long[] positions = new long[shape.size()];
                byte[] groups = new byte[shape.size()];
                int index = 0;
                for (var entry : shape.long2ByteEntrySet()) {
                    positions[index] = entry.getLongKey();
                    groups[index++] = entry.getByteValue();
                }
                tag.putLongArray("Shape", positions);
                tag.putByteArray("Groups", groups);
                tag.putIntArray("Baseline", baseline);
                tag.putLong("Origin", origin.asLong());
            }
        }
    }

    private final class SphereAssemblyTask extends ProjectileTask {
        StormSphere sphere;
        TrialExcavation.Strike strike;
        BlockPos mountain;
        int waiting, gatherDuration;

        @Override Formation formation() { return Formation.FREE_ASSEMBLY; }

        SphereAssemblyTask(int id, BlockPos origin, Vec3 center) { super(id, origin, center); }

        @Override TrialExcavation.Strike strike() { return strike; }
        @Override void cancelBuild() { if (sphere != null) sphere.cancel(); }
        @Override void dispose(boolean unloading) { if (!unloading && strike != null) strike.end(); }
        @Override int amethystCount() {
            int count = 0;
            var anchor = body.plotAnchor();
            for (var offset : StormSphere.CELLS)
                if (StormGeodeSeed.material(level.getBlockState(anchor.offset(offset))) == 3) count++;
            return Math.min(count, StormGeodeSeed.MAX_POWER_BLOCKS);
        }

        @Override boolean prepare(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        StormMemberRegistry reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send) {
            if (phase != GATHER || observers.isEmpty() && strike == null) return false;
            if (strike != null && !strike.valid()) return false;
            elect(observers);
            return storm.aliveCount() >= StormAttackKind.SPHERE.minMembers();
        }

        private ServerPlayer playerTarget(AllayStormData storm,Vec3 core) {
            if (round!=Round.PLAYER || !(level.getPlayerByUUID(target) instanceof ServerPlayer player)
                    || !player.isAlive() || player.isSpectator() || player.isCreative()
                    || !level.canSeeSky(player.blockPosition()) || !StormAttackKind.SPHERE.withinRange(
                    player.getX(),player.getZ(),core.x,core.z,storm.count)) return null;
            return player;
        }

        boolean staffSphere(AllayStormData storm, StormMemberRegistry reserved) {
            if (!sphere.reserve()) return false;
            int n = seats.size(), loaded = sphere.materials.size();
            var ordinary = StormAttackMembers.selectExact(storm.count,storm.dead,reserved.mask(),n-loaded,id+revision);
            if (ordinary.length != n-loaded) { sphere.cancel(); return false; }
            members = new int[n];
            generations = new int[n];
            removedMembers = new int[n];
            Arrays.fill(removedMembers,-1);
            reachable.set(0,n);
            for (int i=0;i<n;i++) assign(i,i<loaded ? sphere.materials.get(i).member() : ordinary[i-loaded],reserved);
            return true;
        }

        private boolean gatherSphere(AllayStormData storm, Vec3 core, StormMemberRegistry reserved, StormMemberReturns.Release release,
                                     StormIdentity identity, Consumer<Frame> send) {
            if (++waiting > gatherDuration + StormAttackScheduler.DOME_RECEIPT_GRACE) {
                spheres.stats.count(StormAttackStats.Reason.GATHER_TIMEOUT);
                return false;
            }
            Vec3 feet;
            if (round == Round.PLAYER) {
                var player=playerTarget(storm,core);
                if (player==null) return false;
                feet=player.position();
            } else {
                if (strike == null && navigation == null || strike != null && !strike.valid()) return false;
                // Hold the confirmed region across planner changes. Revalidate live terrain at launch.
                feet = null;
            }
            elect(synced);
            if (!sphere.valid() || Arrays.stream(members).anyMatch(id -> id<0 || storm.dead.get(id))) {
                releaseCrew(reserved,(id,point,margin) -> {});
                if (!staffSphere(storm,reserved)) return false;
            }
            publishRoster(identity,send);
            if (elected == null ? strike == null || waiting < gatherDuration
                    : !StormGatherRules.ready(StormArrival.live(report, reachable, members, storm.dead).cardinality(),
                    seats.size(), waiting, gatherDuration))
                return true;
            if (data().bodies.size()+work().reserved > ServerConfig.stormGeodeMaxSublevels
                    || !StormSableBodies.space(level,origin)) return false;
            if (round == Round.MOUNTAIN) {
                mountain = StormChase.refresh(level, mountain, core.y - 8);
                if (mountain == null || Vec3.atCenterOf(mountain).distanceToSqr(core) > 256 * 256) return false;
                feet = Vec3.atBottomCenterOf(mountain.above());
            }
            var shot = strike != null ? strike.shot()
                    : StormSableBodies.trajectory(level,naturalCenter,feet,round == Round.MOUNTAIN ? core : null);
            if (shot == null) return false;
            var ledger = sphere.manifest(identity.epoch());
            launched = level.getGameTime();
            try {
                body = StormSableBodies.sphere(level,naturalCenter);
                var tag = body.data();
                tag.put("Build",ledger);
                tag.putLong("Origin",origin.asLong());
                tag.putInt("Round",round.ordinal());
                if (mountain != null) tag.putLong("Mountain",mountain.asLong());
                if (target != null) tag.putUUID("Player",target);
                var v = shot.velocity();
                tag.putDouble("VX",v.x);
                tag.putDouble("VY",v.y);
                tag.putDouble("VZ",v.z);
                tag.putBoolean("PendingImpulse",true);
                body.persist(tag);
                sphere.charge();
                saveBody(launched+FLIGHT_TIMEOUT);
                data().add(body.id(),level.dimension().location(),origin);
                sphere.commit(body.id());
            } catch (RuntimeException failure) {
                sphere.cancel();
                if (body != null) {
                    data().remove(body.id());
                    if (!body.removed()) body.remove();
                    body = null;
                }
                CreateManaIndustry.LOGGER.warn("Failed to assemble storm sphere {}",sphere.operation,failure);
                return false;
            }
            releaseReservation();
            phase = LAUNCH;
            if (round == Round.MOUNTAIN) storm.hands.mountainCooldown = StormSphereAttack.MOUNTAIN_COOLDOWN;
            armSphere();
            releaseCrew(reserved,release);
            send.accept(frame(identity,LAUNCH,center(),0,false));
            spheres.stats.count(StormAttackStats.Reason.LAUNCHED);
            return true;
        }

        void armSphere() {
            var tag = body.data();
            if (tag.getBoolean("PendingImpulse")) {
                var v = new Vec3(tag.getDouble("VX"),tag.getDouble("VY"),tag.getDouble("VZ"));
                body.launchWhenReady(v,() -> {
                    tag.remove("PendingImpulse");
                    body.persist(tag);
                });
            } else body.armed = true;
        }

    }

    private final class TrialChamberTask extends FormationTask {
        StormProjectedShaft grid;
        int gridId;
        TrialAssembly assembly;
        TrialMotion transport;

        @Override Formation formation() { return Formation.PROJECTED; }

        @Override void saveTask(CompoundTag flight) {
            flight.putBoolean("Chamber", true);
            if (grid != null) grid.save(flight);
        }

        TrialChamberTask(int id, BlockPos origin, Vec3 center) {
            super(id, origin, center);
            round = Round.CHAMBER;
        }

        void physics(StormSableBodies.Step step) {
            if (!closed && body.impact == null)
                transport.apply(step, stormCenter, shaft, approach.y, phase == LIFT, level.getGameTime());
        }

        @Override void dispose(boolean unloading) {
            if (assembly != null) {
                if (unloading) assembly.close();
                else returning = assembly;
                assembly = null;
                body = null;
            }
            if (!unloading) closeTrial(false);
        }

        @Override boolean step(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        StormMemberRegistry reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send) {
            if (grid != null && phase <= LIFT) wells.track(gridId, grid, grid.mouth);
            if (phase == GATHER) {
                if (trial == null || now - gatherStarted > GATHER_TIMEOUT) return false;
                if (assembly == null) {
                    elect(observers);
                    if (observers.isEmpty()) {
                        fillUnobserved(storm, reserved);
                        if (occupied.cardinality() != seats.size()) return true;
                    } else {
                        fillGather(storm, reserved, now);
                        publishRoster(identity, send);
                        var arrived = StormArrival.live(report, reachable, members, storm.dead);
                        if (!crewReady(arrived.cardinality(), seats.size())) return true;
                        occupied.or(arrived);
                        for (int i = 0; i < members.length; i++) if (!occupied.get(i)) vacate(i, reserved);
                    }
                }
                try {
                    if (assembly == null) {
                        trial.moving();
                        assembly = TrialAssembly.begin(level, origin, trial.quarry.cargo);
                        body = assembly.body;
                        data().add(body.id(), level.dimension().location(), origin);
                        releaseReservation();
                    }
                    if (!assembly.advance(trial.layout.cargo, trial.layout)) return true;
                    assembly = null;
                } catch (RuntimeException failure) {
                    CreateManaIndustry.LOGGER.warn("Rolling back trial chamber at {}", origin, failure);
                    return false;
                }
                shaft = body.position();
                transport = new TrialMotion(trial.quarry.axis, -1);
                body.data().putDouble("Axis", trial.quarry.axis);
                body.data().putLong("Flip", -1);
                phase = LIFT;
                motionStarted = now;
                body.armed = false;
                // A verified shaft still has floor/step contacts at t=0. Apply
                // the existing geode filter to this body for vertical lift only.
                body.ignoreStaticTerrain(true);
                body.control = this::physics;
                rosterDirty = true;
                publishRoster(identity, send);
                finishTrial(false);
                return true;
            }
            if (phase == LIFT) {
                if (!clearOfMouth(body.bounds().minY, approach.y)) return now - motionStarted < LIFT_TIMEOUT;
                if (!body.ignoreStaticTerrain(false)) return false;
                motionStarted = now;
                phase = CARRY;
                if (grid != null) grid.departed();
                for (int rank = 0; rank < members.length; rank++) if (members[rank] < 0) vacancies.addLast(rank);
                rosterDirty = true;
            }
            transport.follow(body, stormCenter, now);
            elect(observers);
            if (observers.isEmpty()) fillUnobserved(storm, reserved);
            else fillCarry(storm, reserved, now, identity, send);
            publishRoster(identity, send);
            return true;
        }

    }

    private abstract class FormationTask extends StormCarryCrew {
        Round round = Round.NATURAL;

        final BlockPos origin;
        final Vec3 naturalCenter;
        StormSableBodies.Body body;
        Vec3 shaft, approach, stormCenter;
        double radius, shaftRadius;
        float stormRadius;
        void elect(Set<UUID> observers) {
            UUID next = nearest(observers, center());
            if (Objects.equals(elected, next)) return;
            elected = next;
            report.clear();
            fullRoster = rosterDirty = true; // new revision even on A -> B -> A
        }

        long motionStarted;
        int publishedPhase, stormCount;
        boolean reservation, closed, finishing;
        boolean impactBodyHandled;

        FormationTask(int id, BlockPos origin, Vec3 naturalCenter) {
            super(id, StormStructureController.this.work().chase);
            this.origin = origin;
            this.naturalCenter = naturalCenter;
        }

        abstract Formation formation();
        StormGeodeMotion.Orbit savedOrbit() { return null; }
        boolean inRange(Vec3 center) { return true; }
        void saveShape(CompoundTag tag) {}
        void cancelBuild() {}
        void dispose(boolean unloading) {}

        Vec3 center() { return body == null ? naturalCenter : body.position(); }

        boolean advance(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        StormMemberRegistry reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send) {
            if (closed) return false;
            if (finishing) return true;
            this.stormCenter = stormCenter;
            stormCount = storm.count;
            stormRadius = AllayStormData.vortexRadius(storm.count);
            if (body != null && body.removed() && !finishing) {
                // The removal callback distinguishes permanent deletion from unload.
                body.forget();
                return false;
            }
            return step(storm, stormCenter, observers, now, identity, reserved, release, rings, ids, send);
        }

        abstract boolean step(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        StormMemberRegistry reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send);
        @Override void publishRoster(StormIdentity identity, Consumer<Frame> send) {
            if (!rosterDirty) return;
            rosterDirty = false;
            if (phase == LIFT || phase == CARRY && (publishedPhase != CARRY || !changedRanks.isEmpty())) saveFlight(identity);
            revision++;
            boolean delta = phase == CARRY && publishedPhase == CARRY && !fullRoster;
            fullRoster = false;
            report.clear();
            // Reassignment and observer changes invalidate it in retry/elect.
            send.accept(frame(identity, phase, center(), 0, false, delta));
            for (int rank = changedRanks.nextSetBit(0); rank >= 0; rank = changedRanks.nextSetBit(rank + 1))
                removedMembers[rank] = -1;
            changedRanks.clear();
            publishedPhase = phase;
        }

        void resume(StormBodyFlight flight, AllayStormData storm, Vec3 center, StormIdentity identity,
                            StormMemberRegistry reserved, Consumer<Frame> send, Consumer<StormSableBodies.Step> motion) {
            phase = flight.phase();
            motionStarted = Math.min(level.getGameTime(), flight.started());
            shaft = flight.shaft();
            approach = flight.mouth();
            radius = flight.radius();
            shaftRadius = flight.shaftRadius();
            stormCenter = center;
            stormCount = storm.count;
            stormRadius = AllayStormData.vortexRadius(storm.count);
            seats = flight.seats();
            occupied.or(flight.reserve(storm.count, storm.dead, reserved, id));
            // NBT owns the saved array. Assigning a pursuer must not persist it as seated.
            members = flight.crew().clone();
            generations = new int[members.length];
            removedMembers = new int[members.length];
            Arrays.fill(removedMembers, -1);
            chaseUntil = new long[members.length];
            for (int lane = 0; lane < members.length; lane++) {
                if (occupied.get(lane)) generations[lane] = 1;
                else if (phase == CARRY) vacancies.addLast(lane);
            }
            body.retain(true);
            body.ignoreStaticTerrain(phase == LIFT);
            body.armed = round != Round.CHAMBER && phase == CARRY;
            body.control = motion;
            publishedPhase = phase;
            send.accept(frame(identity, phase, center(), 0, true));
        }

        void saveTask(CompoundTag flight) {}

        private void saveFlight(StormIdentity identity) {
            var tag = body.data();
            if (phase != publishedPhase) {
                int[] crew = new int[members.length];
                for (int i = 0; i < crew.length; i++) crew[i] = occupied.get(i) ? members[i] : -1;
                var flight = new StormBodyFlight(phase, motionStarted, shaft, approach, shaftRadius, radius,
                        savedOrbit(), seats, crew).save(identity.epoch());
                saveTask(flight);
                tag.put(StormBodyFlight.KEY, flight);
            } else {
                // The live NBT array belongs to this body. Only changed lanes need updating.
                int[] crew = tag.getCompound(StormBodyFlight.KEY).getIntArray("Crew");
                for (int i = changedRanks.nextSetBit(0); i >= 0; i = changedRanks.nextSetBit(i + 1))
                    crew[i] = occupied.get(i) ? members[i] : -1;
            }
            body.persist(tag);
        }

        void saveBody(long flightUntil) {
            var tag = body.data();
            saveShape(tag);
            tag.remove(StormBodyFlight.KEY);
            tag.putLong("FlightUntil", flightUntil);
            body.persist(tag);
        }

        Frame frame(StormIdentity identity, int phase, Vec3 point, float power, boolean initial) {
            return frame(identity, phase, point, power, initial, false);
        }

        final Frame frame(StormIdentity identity, int phase, Vec3 point, float power, boolean initial, boolean delta) {
            var assignments = new ArrayList<Seat>();
            if (phase <= CARRY && members != null) for (int rank = delta ? changedRanks.nextSetBit(0) : 0;
                    rank >= 0 && rank < members.length; rank = delta ? changedRanks.nextSetBit(rank + 1) : rank + 1) {
                var seat = seats.get(rank);
                if (members[rank] >= 0) {
                    int state = occupied.get(rank) ? OCCUPIED : phase == CARRY ? CHASE : APPROACH;
                    var route = phase == GATHER && routes != null ? routes.get(rank) : null;
                    assignments.add(new Seat(members[rank], seat.local(), seat.sector(), rank, generations[rank],
                            state, route == null ? List.of() : route));
                } else if (delta && removedMembers[rank] >= 0) {
                    assignments.add(new Seat(removedMembers[rank], seat.local(), seat.sector(), rank,
                            generations[rank], RELEASED, List.of()));
                }
            }
            if (phase == CARRY && !uniqueCrew(assignments)) {
                if (delta) return frame(identity,phase,point,power,initial,false);
                // A full snapshot must never advertise two owners. Keep the first
                // (carrying lanes precede jobs), then reconcile on the next revision.
                var seen = new BitSet();
                assignments.removeIf(seat -> {
                    if (seen.get(seat.member())) return true;
                    seen.set(seat.member());
                    return false;
                });
                fullRoster = true;
                CreateManaIndustry.LOGGER.warn("Conflicting geode seats id={} revision={}",id,revision);
            }
            // Terminal frames after CARRY release directly into normal storm flight.
            float guideRadius = (phase == END && this.phase >= CARRY) || phase >= LAUNCH ? 0 : (float) shaftRadius;
            return new Frame(identity, id, phase, body == null ? null : body.id(), point,
                    approach == null ? point : approach, Vec3.atLowerCornerOf(origin),
                    (float) Math.min(96, radius), guideRadius, power, revision, initial, delta, 0, 1,
                    List.copyOf(assignments), 0, false, formation(), null);
        }

        void releaseCrew(StormMemberRegistry reserved, StormMemberReturns.Release release) {
            cancelBuild();
            closeChases();
            if (members == null) return;
            Vec3 from = center();
            for (int member : members) if (member >= 0) {
                if (!reserved.release(id, member) || reserved.get(member)) continue;
                release.accept(member, from, 2);
            }
            members = null;
            report.clear();
            vacancies.clear();
            occupied.clear();
        }

        private boolean inFlightAfterStop() {
            return phase == LAUNCH || phase == IMPACT || phase == CARRY && body.impact != null;
        }

        // Unloading detaches live controls without settling a persisted flight.
        private void unload() {
            dispose(true);
            cancelBuild();
            closeChases();
            if (body != null) {
                body.ignoreStaticTerrain(false);
                body.control = null;
                body.armed = false;
                if (phase < LIFT || phase == IMPACT) body.retain(false);
            }
            releaseReservation();
        }

        final void end(StormIdentity identity, StormMemberRegistry reserved, StormMemberReturns.Release release, Consumer<Frame> send) {
            closed = true;
            dispose(false);
            releaseReservation();
            if (!impactBodyHandled && body != null && !body.removed()) settleBody();
            if (phase > 0 && phase != IMPACT) send.accept(frame(identity, END, center(), 0, false));
            releaseCrew(reserved, release);
        }

        final void settleBody() {
            body.ignoreStaticTerrain(false);
            body.control = null;
            body.armed = false;
            body.impact = null;
            body.retain(false);
            saveBody(0);
            settled.put(body.id(), level.getGameTime());
        }

        void releaseReservation() {
            if (!reservation) return;
            work().reserved--;
            reservation = false;
        }
    }
}

