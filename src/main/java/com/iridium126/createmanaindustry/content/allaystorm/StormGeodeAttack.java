package com.iridium126.createmanaindustry.content.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.*;

import com.iridium126.createmanaindustry.CreateManaIndustry;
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
import net.minecraft.world.phys.Vec3;

/** Server-owned construction, rigid-body control, and attack lifecycle for one storm. */
final class StormGeodeAttack {
    private static final int MAX_TICKETS = 32, CACHE_SIZE = 4096;
    private static final long GATHER_TIMEOUT = 3600, FLIGHT_TIMEOUT = 300;
    private static final long LIFT_TIMEOUT = 1200, ORBIT_ACQUISITION_TIMEOUT = 1200, ORBIT_RECOVERY_GRACE = 100;
    private static final double LOWER_SEAT_LIFT_RISE = 5;
    private static final TicketType<UUID> TICKET = TicketType.create("cmi_storm_geode", UUID::compareTo);
    private static final Map<MinecraftServer, Work> SERVER_WORK = new IdentityHashMap<>();
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, Thread.ofPlatform()
            .daemon().name("cmi-geode-", 0).factory());
    private static final Direction[] SIDES = Direction.values();

    private final ServerLevel level;
    private final StormTerrainHeight terrain;
    private final boolean ownTerrain;
    private final ArrayList<Site> active = new ArrayList<>();
    private final LinkedHashMap<Long, StormGeodeSeed.Candidate> cache = new LinkedHashMap<>(128, .75f, true);
    private final Map<Long, Long> cooldown = new HashMap<>();
    private final Map<UUID, Long> settled = new HashMap<>();
    private StormGeodeSeed replay;
    private boolean resolved;
    private int siteCursor;
    private CompletableFuture<Map<Long, StormGeodeSeed.Candidate>> scan;
    final StormAttackStats stats = new StormAttackStats();

    private static final class Work { int tickets, reserved; }
    record CarrySeat(Vec3 local, int sector) {}
    private record CrewLayout(List<BlockPos> blocks, List<BlockPos> basalt) {}

    static boolean crewReady(int ready, int seats) { return ready * 4 >= seats * 3; }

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
        for (long air : ordered) {
            Vec3 local = Vec3.atCenterOf(BlockPos.of(air).subtract(anchor));
            double angle = Math.atan2(local.z, local.x);
            int sector = Math.floorMod((int) Math.round(angle * 4 / Math.PI), 8);
            result.add(new CarrySeat(local, sector));
        }
        return result;
    }

    StormGeodeAttack(ServerLevel level) { this(level, new StormTerrainHeight(level), true); }
    StormGeodeAttack(ServerLevel level, StormTerrainHeight terrain) { this(level, terrain, false); }
    private StormGeodeAttack(ServerLevel level, StormTerrainHeight terrain, boolean ownTerrain) {
        this.level = level;
        this.terrain = terrain;
        this.ownTerrain = ownTerrain;
    }

    private Work work() { return SERVER_WORK.computeIfAbsent(level.getServer(), unused -> new Work()); }
    private StormGeodeData data() { return StormGeodeData.get(level.getServer()); }

    boolean available() {
        return CreateManaIndustry.SABLE_ACTIVE && ServerConfig.stormGeodeMaxSublevels > 0
                && StormBlast.permitsTerrain(level) && StormGeodeSable.ready(level);
    }

    void tick(AllayStormData storm, Vec3 center, List<ServerPlayer> due, boolean observed, BitSet reserved,
              StormMemberReturns.Release release, StormRings rings, IntSupplier ids, Consumer<Frame> send) {
        long now = level.getGameTime();
        terrain.begin(now);
        var identity = StormIdentity.of(level, storm);
        boolean enabled = available();
        if (enabled && now % 20 == 0) {
            restore(center, now, ids, storm.active);
            if (storm.active && data().free(ServerConfig.stormGeodeMaxSublevels, work().reserved) > 0) {
                search(center);
                openSites(center, now, ids);
            }
        }
        var sites = List.copyOf(active);
        int first = sites.isEmpty() ? 0 : Math.floorMod(siteCursor++, sites.size());
        for (int offset = 0; offset < sites.size(); offset++) {
            Site site = sites.get((first + offset) % sites.size());
            boolean allowed = enabled && (storm.active || site.phase == LAUNCH)
                    && (site.phase > GATHER || site.excavated || StormGeodeSeed.inRange(site.center(), center));
            if (!allowed || !site.advance(storm, center, observed, now, identity, reserved, release, rings, ids, send)) {
                site.end(identity, reserved, release, send);
                active.remove(site);
            }
        }
        for (ServerPlayer player : due) {
            var site = active.stream().filter(candidate -> candidate.phase == CARRY && candidate.orbitReady && candidate.target == null)
                    .min(Comparator.comparingDouble(candidate -> candidate.center().distanceToSqr(player.position()))).orElse(null);
            if (site != null) site.target = player.getUUID();
        }
        if (ownTerrain) terrain.submit();
    }

    void unload() {
        if (scan != null) scan.cancel(false);
        if (ownTerrain) terrain.clear();
        for (Site site : active) {
            if (site.surfaceTask != null) site.surfaceTask.cancel(false);
            if (site.body != null) {
                site.body.ignoreStaticTerrain(false);
                site.body.control = null;
                if (site.phase != LAUNCH) site.body.retain(false);
            }
            site.closeTickets();
            site.releaseReservation();
        }
        if (CreateManaIndustry.SABLE_ACTIVE) StormGeodeSable.unload(level);
        active.clear();
    }

    void terrainChanged(BlockPos pos) {
        for (Site site : active) {
            if (site.phase == GATHER && !site.crewDirty
                    && (site.body == null ? site.footprint.contains(pos.asLong()) : site.body.owns(pos))) {
                site.crewDirty = true;
            }
            if (site.phase > GATHER || site.shaft == null || pos.getY() < Mth.floor(site.shaft.y)
                    || !site.horizontal(pos.getX() + .5, pos.getZ() + .5)) continue;
            site.dirtyColumns.add(BlockPos.asLong(pos.getX(), 0, pos.getZ()));
        }
    }

    static void stop(MinecraftServer server) { SERVER_WORK.remove(server); }

    void ready(int[] ids, int[] counts) {
        for (int i = 0; i < ids.length; i++) for (Site site : active) {
            if (site.id != ids[i] || site.phase != GATHER || site.members == null) continue;
            site.ready = Math.min(counts[i], site.members.length);
            site.readyTick = level.getGameTime();
            break;
        }
    }

    void dead(int member, BitSet reserved) {
        for (Site site : active) if (site.members != null) for (int rank = 0; rank < site.members.length; rank++) {
            if (site.members[rank] != member) continue;
            site.members[rank] = -1;
            if (site.phase == GATHER) site.ready = Math.max(0, site.ready - 1);
            reserved.clear(member);
            return;
        }
    }

    void snapshot(StormIdentity identity, Consumer<Frame> send) {
        for (Site site : active) if (site.members != null) send.accept(site.frame(identity, site.phase, site.center(), 0, true));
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

    private void restore(Vec3 center, long now, IntSupplier ids, boolean stormActive) {
        var saved = data();
        StormGeodeSable.reconcile(level, saved);
        var inUse = new HashSet<UUID>();
        for (Site site : active) if (site.body != null) inUse.add(site.body.id());
        for (var entry : List.copyOf(saved.bodies.entrySet())) {
            if (inUse.contains(entry.getKey()) || !entry.getValue().dimension().equals(level.dimension().location())) continue;
            var body = StormGeodeSable.find(level, entry.getKey());
            if (body == null) continue;
            var tag = body.data();
            if (tag.isEmpty()) continue;
            long expires = tag.getLong("FlightUntil");
            if (expires > now) {
                // A loaded flight or its queued impact already has a controller.
                if (body.armed || body.impact != null) continue;
                var site = recovered(entry.getValue().origin(), body, tag, ids, now);
                site.phase = LAUNCH;
                site.launched = expires - FLIGHT_TIMEOUT;
                body.armed = true;
                active.add(site);
                continue;
            }
            if (expires != 0) {
                tag.remove("FlightUntil");
                body.persist(tag);
                body.retain(false);
            }
            if (body.velocity().lengthSqr() > .04 || !body.onTerrain()) {
                settled.remove(body.id());
                continue;
            }
            if (!stormActive || !StormGeodeSeed.inRange(body.position(), center)
                    || now - settled.computeIfAbsent(body.id(), unused -> now) < 200
                    || cooldown.getOrDefault(entry.getValue().origin().asLong(), 0L) > now) continue;
            active.add(recovered(entry.getValue().origin(), body, tag, ids, now));
        }
    }

    private Site recovered(BlockPos origin, StormGeodeSable.Body body, CompoundTag tag, IntSupplier ids, long now) {
        long[] positions = tag.getLongArray("Shape");
        byte[] groups = tag.getByteArray("Groups");
        var shape = new Long2ByteOpenHashMap(Math.min(positions.length, groups.length));
        for (int i = 0; i < positions.length && i < groups.length; i++) shape.put(positions[i], groups[i]);
        var site = new Site(ids.getAsInt(), origin, body.position(), shape, tag.getIntArray("Baseline"), LongSet.of());
        site.body = body;
        return site;
    }

    private void openSites(Vec3 center, long now, IntSupplier ids) {
        var saved = data();
        int free = saved.free(ServerConfig.stormGeodeMaxSublevels, work().reserved);
        if (free <= 0) return;
        var present = new HashSet<Long>();
        for (Site site : active) present.add(site.origin.asLong());
        for (var record : saved.bodies.values())
            if (record.dimension().equals(level.dimension().location())) present.add(record.origin().asLong());
        var choices = cache.values().stream().filter(candidate -> candidate != null && StormGeodeSeed.inRange(candidate.center(), center)
                        && !present.contains(candidate.origin().asLong()) && cooldown.getOrDefault(candidate.origin().asLong(), 0L) <= now)
                .sorted(Comparator.comparingDouble(candidate -> StormGeodeSeed.horizontalDistanceSquared(candidate.center(), center)))
                .limit(free).toList();
        for (var candidate : choices) {
            admit(candidate, ids.getAsInt(), now);
        }
        if (cooldown.size() > CACHE_SIZE) cooldown.entrySet().removeIf(entry -> entry.getValue() <= now);
    }

    boolean admit(StormGeodeSeed.Candidate candidate, int id, long now) {
        if (data().free(ServerConfig.stormGeodeMaxSublevels, work().reserved) == 0) return false;
        var footprint = new LongOpenHashSet(candidate.shape().keySet());
        footprint.addAll(candidate.interior());
        Site site = new Site(id, candidate.origin(), candidate.center(), candidate.shape(), candidate.counts(), footprint);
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

    private final class Site {
        int id;
        final BlockPos origin;
        final Vec3 naturalCenter;
        final Long2ByteOpenHashMap shape;
        final LongSet footprint;
        final int[] baseline;
        final UUID ticket = UUID.randomUUID();
        final Set<ChunkPos> tickets = new HashSet<>();
        final LongOpenHashSet inFlight = new LongOpenHashSet(), blocked = new LongOpenHashSet();
        StormGeodeSable.Body body;
        StormGeodeMotion.Orbit orbit;
        UUID target;
        Vec3 shaft, approach, ringOffset = Vec3.ZERO, liftOrigin, stormCenter;
        double radius, shaftRadius;
        float stormRadius;
        int[] members;
        List<CarrySeat> seats;
        CrewLayout crew;
        CompletableFuture<List<CarrySeat>> surfaceTask;
        long nextCheck, readyTick, motionStarted, lowSince, launched, excavatedAt, gatherStarted;
        long lastOrbitReadyTick = -1;
        int phase, ready, stormCount;
        boolean reservation, verified, excavated, closed, lowerSeatHeightReached, orbitReady, fired, finishing, crewDirty, refilling;
        boolean impactBodyHandled;

        Site(int id, BlockPos origin, Vec3 naturalCenter, Long2ByteOpenHashMap shape, int[] baseline, LongSet footprint) {
            this.id = id;
            this.origin = origin;
            this.naturalCenter = naturalCenter;
            this.shape = shape;
            this.baseline = baseline;
            this.footprint = footprint;
        }

        Vec3 center() { return body == null ? naturalCenter : body.position(); }

        boolean advance(AllayStormData storm, Vec3 stormCenter, boolean observed, long now, StormIdentity identity,
                        BitSet reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
                        Consumer<Frame> send) {
            if (closed) return false;
            this.stormCenter = stormCenter;
            stormCount = storm.count;
            stormRadius = AllayStormData.vortexRadius(storm.count);
            if (body != null && body.removed() && !finishing) {
                data().remove(body.id());
                body.forget();
                return false;
            }
            if (phase == LAUNCH) {
                if (fired) {
                    fired = false;
                    releaseCrew(reserved, release);
                    send.accept(frame(identity, LAUNCH, center(), 0, false));
                }
                if (body.impact != null && !finishing) impact(identity, send);
                return finishing || now - launched <= FLIGHT_TIMEOUT;
            }
            if (phase == 0) return excavate(storm, now, identity, reserved, rings, send);
            if (!maintainCrew(storm, now, identity, reserved, send)) return false;
            if (phase == GATHER) {
                if (now - gatherStarted > GATHER_TIMEOUT) return false;
                boolean waiting = observed && (!crewReady(ready, members.length) || now - readyTick > 20);
                if (waiting && !crewDirty && surfaceTask == null) return true;
                if (surfaceTask != null && !surfaceTask.isDone()) return true;
                var latest = crewLayout();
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
                        ready = 0;
                        readyTick = lowSince = 0;
                        excavatedAt = now;
                        phase = 0;
                        return true;
                    }
                }
                if (waiting) return true;
                if (!obstacles().isEmpty()) return false;
                if (body == null) {
                    Vec3 ringPoint = Vec3.atLowerCornerOf(origin).add(ringOffset);
                    body = StormGeodeSable.assemble(level, origin, latest.blocks());
                    ringOffset = body.plotOffset(ringPoint);
                    data().add(body.id(), level.dimension().location(), origin);
                    saveBody(0);
                    releaseReservation();
                    refilling = StormBlast.refillGeode(level, footprint, () -> {
                        refilling = false;
                        if (phase >= CARRY || closed) closeTickets();
                    });
                }
                body.retain(true);
                liftOrigin = body.position();
                motionStarted = now;
                phase = LIFT;
                body.ignoreStaticTerrain(true);
                body.control = this::physics;
                send.accept(frame(identity, phase, center(), 0, false));
                return true;
            }
            if (phase == LIFT) {
                boolean aboveLowerSeatHeight = body.position().y >= lowerSeatOpenY();
                if (!lowerSeatHeightReached || !aboveLowerSeatHeight || body.bounds().minY <= approach.y + .5) {
                    // Even a shallow shaft gets a LIFT update at the lower-seat threshold.
                    lowerSeatHeightReached |= aboveLowerSeatHeight;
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
                send.accept(frame(identity, phase, center(), 0, false));
            }
            if (orbitReady) lastOrbitReadyTick = now;
            return !orbitExpired(now, motionStarted, lastOrbitReadyTick);
        }


        private boolean excavate(AllayStormData storm, long now, StormIdentity identity,
                                 BitSet reserved, StormRings rings, Consumer<Frame> send) {
            if (excavated && now - excavatedAt > GATHER_TIMEOUT) return false;
            if (now < nextCheck || shape.isEmpty()) return true;
            nextCheck = now + 4;
            if (shaft == null && !defineShaft()) return false;
            int available = StormAttackMembers.available(storm.count, storm.dead, reserved);
            if (seats != null && available < seats.size()) {
                closeTickets();
                return true;
            }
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
                            }));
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
            if (available < seats.size()) {
                closeTickets();
                return true;
            }
            members = StormAttackMembers.selectExact(storm.count, storm.dead, reserved, seats.size(), id ^ storm.stormSeed);
            if (members.length != seats.size()) {
                members = null;
                closeTickets();
                return true;
            }
            StormAttackMembers.reserve(reserved, members);
            phase = GATHER;
            gatherStarted = now;
            send.accept(frame(identity, phase, center(), 0, true));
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

        private boolean maintainCrew(AllayStormData storm, long now, StormIdentity identity, BitSet reserved,
                                     Consumer<Frame> send) {
            int survivors = 0;
            for (int member : members) if (member >= 0) survivors++;
            if (phase == GATHER) ready = Math.min(ready, survivors);
            if (survivors * 2 < members.length) {
                if (lowSince == 0) lowSince = now;
                if (now - lowSince >= 40) return false;
            } else lowSince = 0;
            if (survivors != members.length && now % 20 == 0) {
                int available = StormAttackMembers.available(storm.count, storm.dead, reserved);
                int[] replacements = StormAttackMembers.selectExact(storm.count, storm.dead, reserved,
                        Math.min(available, members.length - survivors), id ^ (int) now);
                if (replacements.length > 0) {
                    int index = 0;
                    for (int rank = 0; rank < members.length && index < replacements.length; rank++)
                        if (members[rank] < 0) members[rank] = replacements[index++];
                    StormAttackMembers.reserve(reserved, replacements);
                    send.accept(frame(identity, phase, center(), 0, true));
                }
            }
            return true;
        }

        private void impact(StormIdentity identity, Consumer<Frame> send) {
            finishing = true;
            body.armed = false;
            var landing = body.impact;
            var blocks = liveBlocks();
            int solid = 0;
            for (long key : shape.keySet())
                if (StormGeodeSeed.material(level.getBlockState(plotPos(BlockPos.of(key)))) != 0) solid++;
            float power = StormGeodeSeed.power(solid);
            var impact = new StormBlast.GeodeImpact(blocks, () -> !closed, this::finishImpactBody, () -> {
                send.accept(frame(identity, IMPACT, landing, power, false));
                finishing = false;
                closed = true;
            });
            StormBlast.enqueueGeodeImpact(level, landing, power,
                    pos -> !StormGeodeSable.inPlot(level, pos) && !naturalBlock(pos), impact, result -> {
                if (closed) return;
                if (body.removed()) forgetImpactBody();
                finishing = false;
                closed = true;
            });
        }

        private void finishImpactBody() {
            if (body.removed() || liveBlocks().isEmpty()) {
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

        private void physics(StormGeodeSable.Step step) {
            if (closed || phase == LAUNCH) return;
            Vec3 at = body.position();
            Vec3 velocity = body.velocity();
            if (target != null) {
                var player = level.getPlayerByUUID(target);
                target = null;
                if (player instanceof ServerPlayer serverPlayer && serverPlayer.isAlive() && !serverPlayer.isSpectator()
                        && level.canSeeSky(serverPlayer.blockPosition()) && launch(step, serverPlayer, at, velocity)) return;
            }
            Vec3 goal;
            Vec3 reference = Vec3.ZERO;
            if (phase == LIFT) {
                goal = new Vec3(shaft.x, Math.max(approach.y + at.y - body.bounds().minY + 3, lowerSeatOpenY() + 1), shaft.z);
            } else {
                double elapsed = (level.getGameTime() - motionStarted) / 20d;
                Vec3 offset = orbit.offset(elapsed);
                goal = stormCenter.add(offset);
                goal = new Vec3(goal.x, Math.max(approach.y + radius + 3,
                        Math.min(level.getMaxBuildHeight() + 48, goal.y)), goal.z);
                reference = orbit.offset(elapsed + step.dt).subtract(offset).scale(1 / step.dt);
                boolean clear = clearOrbit(goal);
                orbitReady = clear && at.distanceToSqr(goal) < 144;
                if (!clear) {
                    goal = new Vec3(at.x, Math.max(at.y, approach.y + radius + 6), at.z);
                    reference = Vec3.ZERO;
                }
            }
            var desired = StormGeodeMotion.cap(goal.subtract(at).scale(1.4).add(reference), phase == CARRY ? 13 : 7);
            Vec3 correction = StormGeodeMotion.cap(desired.subtract(velocity).scale(3.25), 27);
            step.impulse(correction.subtract(step.gravity).scale(step.dt));
        }

        private boolean clearOrbit(Vec3 goal) {
            var chunk = new ChunkPos(BlockPos.containing(goal));
            if (level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null) {
                if (level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Mth.floor(goal.x), Mth.floor(goal.z))
                        > goal.y - radius) return false;
            } else if (terrain.height(Mth.floor(goal.x), Mth.floor(goal.z)) > goal.y - radius) return false;
            for (Site other : active) if (other != this && other.body != null && other.id < id && other.phase != LAUNCH) {
                double distance = radius + other.radius + 3;
                if (other.body.position().distanceToSqr(goal) < distance * distance) return false;
            }
            return true;
        }

        private boolean launch(StormGeodeSable.Step step, ServerPlayer player, Vec3 at, Vec3 currentVelocity) {
            Vec3 target = player.position();
            if (!StormAttackKind.GEODE.withinRange(target.x, target.z, stormCenter.x, stormCenter.z, stormCount))
                return false;
            var aim = target.add(0, Math.max(1, at.y - body.bounds().minY + .25), 0);
            for (double seconds = 2; seconds <= 10; seconds += .75) {
                var shot = StormGeodeMotion.solve(at, aim, step.gravity, step.drag, step.dt, seconds, 72);
                if (shot == null || obstructed(shot, at)) continue;
                phase = LAUNCH;
                launched = level.getGameTime();
                body.armed = true;
                body.control = null;
                step.impulse(shot.velocity().subtract(currentVelocity));
                saveBody(launched + FLIGHT_TIMEOUT);
                fired = true;
                stats.count(StormAttackStats.Reason.LAUNCHED);
                return true;
            }
            return false;
        }

        private boolean obstructed(StormGeodeMotion.Shot shot, Vec3 from) {
            var bounds = body.bounds();
            var probes = new Vec3[]{Vec3.ZERO,
                    new Vec3(bounds.minX - from.x + .25, 0, 0), new Vec3(bounds.maxX - from.x - .25, 0, 0),
                    new Vec3(0, 0, bounds.minZ - from.z + .25), new Vec3(0, 0, bounds.maxZ - from.z - .25),
                    new Vec3(0, bounds.minY - from.y + .05, 0), new Vec3(0, bounds.maxY - from.y - .25, 0)};
            Vec3 previous = from;
            for (int segment = 1; segment <= 12; segment++) {
                Vec3 next = from.add(shot.displacementAt(shot.steps() * segment / 12));
                if (!loadedPath(previous, next, bounds.getXsize() * .5, bounds.getZsize() * .5)) return true;
                for (Vec3 probe : probes)
                    if (body.trajectoryBlocked(previous.add(probe), next.add(probe))) return true;
                previous = next;
            }
            return false;
        }

        private boolean loadedPath(Vec3 from, Vec3 to, double halfX, double halfZ) {
            int minX = Mth.floor(Math.min(from.x, to.x) - halfX) >> 4;
            int maxX = Mth.floor(Math.max(from.x, to.x) + halfX) >> 4;
            int minZ = Mth.floor(Math.min(from.z, to.z) - halfZ) >> 4;
            int maxZ = Mth.floor(Math.max(from.z, to.z) + halfZ) >> 4;
            for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++)
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
            return true;
        }

        private boolean defineShaft() {
            shaft = center();
            double extent = 0, height = Double.NEGATIVE_INFINITY, low = Double.POSITIVE_INFINITY;
            Iterable<BlockPos> blocks = body == null ? () -> footprint.longStream().mapToObj(BlockPos::of).iterator()
                    : body.blocks();
            for (BlockPos pos : blocks) {
                Vec3 at = body == null ? Vec3.atCenterOf(pos) : body.transform(Vec3.atCenterOf(pos));
                extent = Math.max(extent, Math.hypot(at.x - shaft.x, at.z - shaft.z));
                height = Math.max(height, at.y);
                low = Math.min(low, at.y);
                if (body == null) roof.merge(BlockPos.asLong(pos.getX(), 0, pos.getZ()), pos.getY(), Math::max);
            }
            if (!Double.isFinite(height)) return false;
            shaftRadius = extent + 1.3;
            radius = Math.hypot(extent + 1, Math.max(height - shaft.y, shaft.y - low) + 1);
            Vec3 ringPoint = new Vec3(shaft.x, height + 1.9, shaft.z);
            ringOffset = body == null ? ringPoint.subtract(Vec3.atLowerCornerOf(origin)) : body.plotOffset(ringPoint);
            approach = new Vec3(shaft.x, height + 1.5, shaft.z);
            return true;
        }

        private final Map<Long, Integer> roof = new HashMap<>();
        private final Map<Long, BlockPos> frontier = new HashMap<>();
        private final LongOpenHashSet dirtyColumns = new LongOpenHashSet();
        private Set<ChunkPos> shaftChunks;
        private boolean rimReady;
        private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap drillRetry =
                new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

        private boolean loadShaft(boolean allowCold) {
            if (shaftChunks == null) {
                shaftChunks = new LinkedHashSet<>();
                for (int x = Mth.floor(shaft.x - shaftRadius); x <= Mth.floor(shaft.x + shaftRadius); x++)
                    for (int z = Mth.floor(shaft.z - shaftRadius); z <= Mth.floor(shaft.z + shaftRadius); z++)
                        if (horizontal(x + .5, z + .5)) {
                            shaftChunks.add(new ChunkPos(x >> 4, z >> 4));
                            dirtyColumns.add(BlockPos.asLong(x, 0, z));
                        }
                if (body == null) for (long key : footprint) shaftChunks.add(new ChunkPos(BlockPos.of(key)));
            }
            if (tickets.isEmpty()) {
                if (work().tickets + shaftChunks.size() > MAX_TICKETS) return false;
                if (!allowCold) for (ChunkPos pos : shaftChunks)
                    if (level.getChunkSource().getChunkNow(pos.x, pos.z) == null) return false;
                // Terrain may have changed while a completed shaft had no tickets.
                if (rimReady) for (int x = Mth.floor(shaft.x - shaftRadius); x <= Mth.floor(shaft.x + shaftRadius); x++)
                    for (int z = Mth.floor(shaft.z - shaftRadius); z <= Mth.floor(shaft.z + shaftRadius); z++)
                        if (horizontal(x + .5, z + .5)) dirtyColumns.add(BlockPos.asLong(x, 0, z));
                for (ChunkPos pos : shaftChunks) {
                    tickets.add(pos);
                    work().tickets++;
                    level.getChunkSource().addRegionTicket(TICKET, pos, 0, ticket);
                }
            }
            for (ChunkPos pos : shaftChunks)
                if (level.getChunkSource().getChunkNow(pos.x, pos.z) == null) return false;
            if (rimReady) return true;
            double rim = approach.y - 1;
            for (int x = Mth.floor(shaft.x - shaftRadius); x <= Mth.floor(shaft.x + shaftRadius); x++)
                for (int z = Mth.floor(shaft.z - shaftRadius); z <= Mth.floor(shaft.z + shaftRadius); z++)
                    if (horizontal(x + .5, z + .5)) rim = Math.max(rim, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z));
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
                int bottom = Mth.floor(shaft.y);
                frontier.remove(column);
                for (int y = top; y >= bottom; y--) {
                    cursor.set(x, y, z);
                    if (!canDrill(cursor) || level.getBlockState(cursor).getCollisionShape(level, cursor).isEmpty())
                        continue;
                    frontier.put(column, cursor.immutable());
                    break;
                }
            }
            dirtyColumns.clear();
            var result = new ArrayList<>(frontier.values());
            result.sort(Comparator.<BlockPos>comparingInt(BlockPos::getY).reversed().thenComparingLong(BlockPos::asLong));
            return result;
        }

        private boolean horizontal(double x, double z) {
            double dx = x - shaft.x, dz = z - shaft.z;
            return dx * dx + dz * dz <= shaftRadius * shaftRadius;
        }

        private boolean inside(BlockPos pos) {
            if (pos.getY() + .5 < shaft.y || !horizontal(pos.getX() + .5, pos.getZ() + .5)) return false;
            return body != null ? pos.getY() + .5 >= body.bounds().minY
                    : pos.getY() > roof.getOrDefault(BlockPos.asLong(pos.getX(), 0, pos.getZ()), Integer.MIN_VALUE);
        }

        private boolean canDrill(BlockPos pos) {
            return inside(pos) && (body != null || !footprint.contains(pos.asLong())) && !naturalBlock(pos);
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

        private void saveBody(long flightUntil) {
            var tag = body.data();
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
            tag.putLong("FlightUntil", flightUntil);
            body.persist(tag);
        }

        private double lowerSeatOpenY() { return liftOrigin.y + LOWER_SEAT_LIFT_RISE; }

        Frame frame(StormIdentity identity, int phase, Vec3 point, float power, boolean roster) {
            var assignments = new ArrayList<Seat>();
            if (roster && members != null) for (int rank = 0; rank < members.length; rank++) {
                var seat = seats.get(rank);
                if (members[rank] >= 0) assignments.add(new Seat(members[rank], seat.local, seat.sector, rank));
            }
            return new Frame(identity, id, phase, body == null ? null : body.id(), point,
                    approach == null ? point : approach, Vec3.atLowerCornerOf(origin), ringOffset,
                    (float) Math.min(96, radius), (float) shaftRadius, phase == LIFT ? (float) lowerSeatOpenY() : 0, power,
                    List.copyOf(assignments));
        }

        private void releaseCrew(BitSet reserved, StormMemberReturns.Release release) {
            if (members == null) return;
            for (int member : members) if (member >= 0) {
                reserved.clear(member);
                release.accept(member, center(), 2);
            }
            members = null;
        }

        private void end(StormIdentity identity, BitSet reserved, StormMemberReturns.Release release, Consumer<Frame> send) {
            closed = true;
            if (surfaceTask != null) surfaceTask.cancel(false);
            if (!refilling) closeTickets();
            releaseReservation();
            if (!impactBodyHandled && body != null && !body.removed()) settleBody();
            if (phase > 0) send.accept(frame(identity, END, center(), 0, false));
            releaseCrew(reserved, release);
            cooldown.put(origin.asLong(), level.getGameTime() + 200);
        }

        private void settleBody() {
            body.ignoreStaticTerrain(false);
            body.control = null;
            body.armed = false;
            body.impact = null;
            body.retain(false);
            saveBody(0);
            settled.put(body.id(), level.getGameTime());
        }

        private void closeTickets() {
            if (tickets.isEmpty()) return;
            for (ChunkPos pos : tickets) level.getChunkSource().removeRegionTicket(TICKET, pos, 0, ticket);
            work().tickets -= tickets.size();
            tickets.clear();
        }

        private void releaseReservation() {
            if (!reservation) return;
            work().reserved--;
            reservation = false;
        }
    }
}

