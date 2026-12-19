package com.iridium126.createmanaindustry.content.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.*;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodeFlight.Round;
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
final class StormGeodeAttack {
    private static final int MAX_TICKETS = 32, CACHE_SIZE = 4096;
    private static final long GATHER_TIMEOUT = 3600, FLIGHT_TIMEOUT = 300;
    private static final long LIFT_TIMEOUT = 1200, ORBIT_ACQUISITION_TIMEOUT = 1200, ORBIT_RECOVERY_GRACE = 1200;
    private static final long CHASE_TIMEOUT = 600;
    private static final TicketType<UUID> TICKET = TicketType.create("cmi_storm_geode", UUID::compareTo);
    private static final Map<MinecraftServer, Work> SERVER_WORK = new IdentityHashMap<>();
    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, Thread.ofPlatform()
            .daemon().name("cmi-geode-", 0).factory());
    private static final Direction[] SIDES = Direction.values();

    private final ServerLevel level;
    private final ArrayList<Site> active = new ArrayList<>();
    private final LinkedHashMap<Long, StormGeodeSeed.Candidate> cache = new LinkedHashMap<>(128, .75f, true);
    private final Map<Long, Long> cooldown = new HashMap<>();
    private final Map<UUID, Long> settled = new HashMap<>();
    private StormGeodeSeed replay;
    private boolean resolved;
    private int siteCursor;
    StormWarehouse inventory;
    private final StormChain chains = new StormChain();
    private final int[] pressure = new int[StormMachine.Kind.values().length];
    private CompletableFuture<Map<Long, StormGeodeSeed.Candidate>> scan;
    final StormAttackStats stats = new StormAttackStats();

    static final class ChaseBudget {
        private final SequencedSet<Object> waiting = new LinkedHashSet<>();
        private int occupied;

        int claim(Object site, int requested) {
            if (requested == 0) { waiting.remove(site); return 0; }
            waiting.add(site);
            int remaining = remaining();
            if (waiting.getFirst() != site || remaining <= 0) return 0;
            waiting.removeFirst();
            waiting.add(site);
            int count = Math.min(requested, Math.min(16, remaining));
            occupied += count;
            return count;
        }

        boolean deferIfFull(Object site) {
            if (remaining() > 0) return false;
            waiting.add(site);
            return true;
        }

        private int remaining() { return ServerConfig.stormGeodeMaxPursuers - occupied; }
        void release() { occupied--; }
        void leave(Object site) { waiting.remove(site); }
        int occupied() { return occupied; }
    }

    private static final class Work {
        int tickets, reserved, building;
        final Set<StormGeodeAttack> producers = new HashSet<>();
        final ChaseBudget chase = new ChaseBudget();
    }
    record CarrySeat(Vec3 local, int sector) {}
    private record CrewLayout(List<BlockPos> blocks, List<BlockPos> basalt) {}

    static boolean crewReady(int ready, int seats) { return seats > 0 && ready * 10 >= seats * 9; }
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

    static CarrySeat seatAt(long cell) {
        Vec3 local = Vec3.atCenterOf(BlockPos.of(cell));
        int sector = Math.floorMod((int) Math.round(Math.atan2(local.z, local.x) * 4 / Math.PI), 8);
        return new CarrySeat(local, sector);
    }

    StormGeodeAttack(ServerLevel level) {
        this.level = level;
    }

    private Work work() { return SERVER_WORK.computeIfAbsent(level.getServer(), unused -> new Work()); }
    private StormGeodeData data() { return StormGeodeData.get(level.getServer()); }

    StormChase navigation;
    StormTerrainHeight terrain;
    private long retryMountain;
    private BlastCommit carving;

    private int naturalSlots() {
        int free = data().free(ServerConfig.stormGeodeMaxSublevels,work().reserved);
        return work().producers.isEmpty() || work().building > 0 ? free : Math.max(0,free-1);
    }

    private boolean producing() {
        if (inventory.total(net.minecraft.world.item.Items.AMETHYST_BLOCK)>=StormSphere.CELLS.size()) return true;
        int installed=0;
        for (var site : active) if (site.phase==CARRY && site.target==null) installed|=site.capabilities();
        return (installed & REQUIRED)==REQUIRED && (installed & GLASS_SOURCES)!=0;
    }

    private boolean canBuild(AllayStormData storm) {
        return inventory != null && storm.active && !synced.isEmpty()
                && storm.aliveCount() >= StormAttackKind.GEODE.minMembers();
    }

    static final int PLAYER_GATHER_TIMEOUT=200;
    private enum SphereRequest {
        RETARGETED, RESERVED, NO_CAPACITY, NO_SPACE, NO_MATERIAL, NO_CREW;
        boolean accepted() { return this==RETARGETED || this==RESERVED; }
    }

    // A paired refinery is a capability in its own right, even when isolated machines exist elsewhere.
    private static final int REFINERY=1 << StormMachine.Kind.values().length;
    private static final int MIX_AND_MIST=(1 << StormMachine.Kind.MIX.ordinal()) | (1 << StormMachine.Kind.MIST.ordinal());

    private static final int REQUIRED=REFINERY | (1 << StormMachine.Kind.CRUSH.ordinal()) | (1 << StormMachine.Kind.WASH.ordinal());
    private static final int GLASS_SOURCES=(1 << StormMachine.Kind.SMELT.ordinal()) | (1 << StormMachine.Kind.GLASS_LINE.ordinal());
    private static final int POWERED_LINE=REFINERY << 1;

    static int loss(int installed, int redundant, boolean relay) {
        if (installed==0) return 0;
        int unique=Integer.bitCount(installed & ~redundant)+(relay ? 1 : 0);
        return unique*32+Integer.bitCount(installed);
    }

    private void targetNatural(ServerPlayer player) {
        int seen=0, redundant=0;
        for (var site : active) if (site.canFire()) {
            int mask=site.capabilities();
            redundant|=seen & mask;
            seen|=mask;
        }
        Site best=null;
        int cost=Integer.MAX_VALUE;
        double distance=Double.POSITIVE_INFINITY;
        for (var site : active) if (site.canFire()) {
            int score=loss(site.capabilities(),redundant,chains.relays(site.factory));
            if (score>cost) continue;
            double d=site.center().distanceToSqr(player.position());
            if (score==cost && d>=distance) continue;
            best=site;
            cost=score;
            distance=d;
        }
        if (best!=null) best.target=player.getUUID();
    }

    private SphereRequest requestSphere(AllayStormData storm, Vec3 center, ServerPlayer player, BlockPos mountain,
                               BitSet reserved, IntSupplier ids, StormIdentity identity, Consumer<Frame> send) {
        if (player != null) {
            for (var site : active) if (site.phase == GATHER && site.round == Round.MOUNTAIN) {
                site.round = Round.PLAYER;
                site.target = player.getUUID();
                site.mountain = null;
                site.waiting = 0;
                return SphereRequest.RETARGETED;
            }
        }
        if (data().free(ServerConfig.stormGeodeMaxSublevels,work().reserved) <= 0) return SphereRequest.NO_CAPACITY;
        if (inventory.available(net.minecraft.world.item.Items.AMETHYST_BLOCK) < StormSphere.CELLS.size())
            return SphereRequest.NO_MATERIAL;
        Vec3 feet = player != null ? player.position() : Vec3.atBottomCenterOf(mountain.above());
        int height = Math.min(level.getMaxBuildHeight()-6, Mth.floor(center.y+AllayStormData.vortexRadius(storm.count)+7));
        if (height<center.y+6) return SphereRequest.NO_SPACE;
        BlockPos origin = BlockPos.containing(center.x,height,center.z);
        for (int i=0; i<8; i++, origin=origin.above(12)) {
            if (origin.getY()+5 >= level.getMaxBuildHeight()) break;
            boolean overlaps = false;
            for (var other : active) if (other.sphere != null && other.phase == GATHER
                    && other.origin.distSqr(origin)<144) { overlaps=true; break; }
            if (overlaps || !StormGeodeSable.space(level,origin)) continue;
            Vec3 at = Vec3.atCenterOf(origin);
            if (StormGeodeSable.trajectory(level,at,feet) == null) continue;
            var shape = new Long2ByteOpenHashMap();
            for (var offset : StormSphere.CELLS) shape.put(origin.offset(offset).asLong(),(byte)3);
            var site = new Site(ids.getAsInt(),origin,at,shape,new int[]{0,0,0,shape.size()},LongSet.of());
            site.sphere = new StormSphere(inventory);
            site.round = player == null ? Round.MOUNTAIN : Round.PLAYER;
            site.target = player == null ? null : player.getUUID();
            site.mountain = mountain;
            site.radius = 4.5;
            site.shaftRadius = 7;
            site.approach = at.add(0,-5,0);
            site.phase = GATHER;
            site.seats = StormSphere.SEATS;
            if (!site.staffSphere(storm,reserved)) return SphereRequest.NO_CREW;
            active.add(site);
            work().building++;
            work().reserved++;
            site.reservation = true;
            site.elect(synced);
            site.publishRoster(identity,send);
            return SphereRequest.RESERVED;
        }
        return SphereRequest.NO_SPACE;
    }

    private void spheres(AllayStormData storm, Vec3 center, BitSet reserved, StormMemberReturns.Release release,
                         IntSupplier ids, StormIdentity identity, Consumer<Frame> send) {
        if (storm.hands.mountainCooldown > 0) storm.hands.mountainCooldown--;
        if (carving != null && carving.done()) {
            carving = null;
            if (terrain != null) terrain.clear();
            if (navigation != null) navigation.replan();
        }
        boolean occupied = false;
        for (var it = active.iterator(); it.hasNext();) {
            var site = it.next();
            if (site.sphere != null && site.phase == GATHER && !site.gatherSphere(storm,center,reserved,release,identity,send)) {
                it.remove();
                site.end(identity,reserved,release,send);
                // The failed gather never committed. Reuse its draw only for a still valid player.
                var player=site.playerTarget(storm,center);
                if (player!=null) targetNatural(player);
                continue;
            }
            if (site.round == Round.MOUNTAIN) occupied = true;
        }
        if (!occupied && storm.hands.mountainCooldown == 0 && carving == null
                && navigation != null && navigation.mountain()!=null && inventory.production.ticks >= retryMountain) {
            retryMountain = inventory.production.ticks + 10;
            requestSphere(storm,center,null,navigation.mountain(),reserved,ids,identity,send);
        }
    }

    boolean available() {
        return CreateManaIndustry.SABLE_ACTIVE && ServerConfig.stormGeodeMaxSublevels > 0
                && StormBlast.permitsTerrain(level) && StormGeodeSable.ready(level);
    }

    void tick(AllayStormData storm, Vec3 center, List<ServerPlayer> due, Set<UUID> observers, BitSet reserved,
              StormMemberReturns.Release release, StormRings rings, IntSupplier ids, Consumer<Frame> send) {
        long now = level.getGameTime();
        var identity = StormIdentity.of(level, storm);
        if (observers != synced) {
            synced.clear();
            synced.addAll(observers);
        }
        boolean enabled = available();
        if (navigation != null && (!enabled || !canBuild(storm))) navigation.evidence(null);
        if (!enabled || !storm.active) work().producers.remove(this);
        else if (inventory != null && producing()) work().producers.add(this);
        else work().producers.remove(this);
        if (!identity.equals(wellIdentity) || !storm.active) {
            wells.clear();
            visibleWells.clear();
            wellIdentity = identity;
        }
        if (!enabled && CreateManaIndustry.SABLE_ACTIVE && now % 20 == 0)
            StormGeodeSable.cancelDisabledFlights(level);
        if (enabled && now % 20 == 0) {
            // Only new geode attacks need the alive-member threshold; flights already in
            // progress keep advancing through the site loop below.
            boolean recruiting = storm.active
                    && storm.aliveCount() >= StormAttackKind.GEODE.minMembers();
            if (lastRestore != now) restore(center, now, ids, recruiting, storm, reserved, send, release);
            if (recruiting && naturalSlots() > 0) {
                search(center);
                openSites(center, now, ids);
            }
        }
        drilling.clear();
        var sites = List.copyOf(active);
        int first = sites.isEmpty() ? 0 : Math.floorMod(siteCursor++, sites.size());
        for (int offset = 0; offset < sites.size(); offset++) {
            Site site = sites.get((first + offset) % sites.size());
            boolean allowed = enabled && (storm.active || site.phase == LAUNCH || site.phase == IMPACT
                    || site.phase == CARRY && site.body.impact != null)
                    && (site.phase > GATHER || site.excavated || StormGeodeSeed.inRange(site.center(), center));
            if (!allowed || !site.advance(storm, center, observers, now, identity, reserved, release, rings, ids, send)) {
                site.end(identity, reserved, release, send);
                active.remove(site);
            }
            if (storm.active && site.rimReady) {
                if (!wells.containsKey(site.shaftId))
                    wells.put(site.shaftId, new Well(site.shaftId, site.shaft, site.approach, (float) site.shaftRadius));
                if (!site.closed && site.phase == 0 && !site.excavated) drilling.add(site.shaftId);
            }
        }
        publishWells(identity, center, storm.count, send);
        for (ServerPlayer player : due) {
            if (enabled && canBuild(storm)
                    && requestSphere(storm,center,player,null,reserved,ids,identity,send).accepted()) continue;
            targetNatural(player);
        }
        if (!enabled || !canBuild(storm)) {
            chains.clear();
            chains.publish(level,identity,synced);
            return;
        }
        spheres(storm,center,reserved,release,ids,identity,send);
        inventory.production.ticks++;
        chains.begin();
        inventory.washer = inventory.accelerator = inventory.crusher = false;
        inventory.pendingGlass = inventory.glassInProcess = 0;
        inventory.basinIron = inventory.basinGlass = 0;
        for (var s : active) if (s.phase == CARRY && s.orbitReady && s.target==null && s.factory!=null
                && s.body.impact == null && !s.body.removed() && level.isLoaded(s.anchor())) {
            for (var machine : s.factory.machines) {
                if (now % 20 == 0) machine.sample(level);
                if (machine.kind == StormMachine.Kind.CRUSH) inventory.crusher = true;
                if (machine.kind == StormMachine.Kind.GLASS_LINE) inventory.accountGlass(machine);
                chains.offer(s.factory,machine);
                if (machine.kind == StormMachine.Kind.WASH) inventory.washer = true;
                if (machine.kind == StormMachine.Kind.MIX) {
                    inventory.basinIron += machine.nuggets;
                    inventory.basinGlass += machine.glass + machine.bufferedGlass;
                }
            }
        }
        if (inventory.production.ticks % 20 == 0) updatePressure();
        chains.tick(now);
        chains.publish(level,identity,synced);
        int slices = 2;
        // Lock launches before spending a construction slice. Rotate first choice across bodies.
        for (int offset = 0; offset < sites.size(); offset++) {
            Site site = sites.get((first + offset) % sites.size());
            if (site.closed || site.phase != CARRY || !site.orbitReady || site.target != null
                    || site.body.impact != null || site.body.removed() || !level.isLoaded(site.anchor())) continue;
            if (slices-- > 0) site.produce(storm,reserved,release,identity,send,demand(site));
            else if (now % 5 == 0 && site.factory != null) {
                site.factory.recruit(storm,reserved,release,task -> dispatch(site.body.id(),task));
            }
            if (site.factory != null) {
                site.factory.logistics.tick(storm,inventory,reserved,release,task -> dispatch(site.body.id(),task));
                site.publishRoster(identity,send);
            }
        }
    }

    void factoryStatus(List<String> lines) {
        lines.add("chain glass delivered " + chains.delivered);
        for (var site : active) if (site.factory!=null)
            for (var m : site.factory.machines) {
                var p=m.stats;
                lines.add("site "+site.id+" "+m.kind+" ticks "+p.ticks+", withdrawn "+p.withdrawn
                        +", processing "+p.processing+", starved "+p.starved+", blocked "+p.blocked
                        +", waiting "+p.waiting+", dry "+p.dry+", overloaded "+p.overloaded
                        +(m.kind==StormMachine.Kind.GLASS_LINE ? ", cobble "+m.buffer+"/1728, inbound "+m.inbound
                        +", delivery "+m.latency+"t, packages "+m.parcels : ""));
            }
    }

    private void updatePressure() {
        int[] demand = new int[pressure.length];
        for (var s : active) if (s.phase==CARRY && s.factory!=null && s.target==null)
            for (var m : s.factory.machines) demand[m.kind.ordinal()]++;
        for (var k : StormMachine.Kind.values()) {
            int i = k.ordinal();
            int batches = inventory.backlog(k)/k.batchSize();
            pressure[i] = demand[i]>0 && batches>=demand[i] ? Math.min(5,pressure[i]+1) : 0;
        }
    }

    private List<StormMachine.Kind> demand(Site site) {
        var kinds = StormMachine.Kind.values();
        int[] counts = new int[kinds.length], recent = new int[kinds.length];
        boolean[] stalled = new boolean[kinds.length];
        var local = EnumSet.noneOf(StormMachine.Kind.class);
        for (var s : active) if (s.phase == CARRY && s.factory != null && s.target == null) {
            for (var m : s.factory.machines) {
                int k = m.kind.ordinal();
                counts[k]++;
                recent[k] += m.throughput;
                stalled[k] |= m.overloaded || m.idle > 40 || m.previousOutput >= 64;
                if (s == site) local.add(m.kind);
            }
        }
        int installed = Arrays.stream(counts).sum();
        // Keep space for missing types, including the paired mixer and atomizer.
        int spare = Math.max(kinds.length,ServerConfig.stormGeodeMaxSublevels*2)-installed;
        for (int count : counts) if (count==0) spare--;
        var result = new ArrayList<StormMachine.Kind>();
        for (var k : kinds) {
            if (local.contains(k) || site.factory!=null && !StormFactory.compatible(site.factory.machines,k)) continue;
            boolean paired = k==StormMachine.Kind.MIX || k==StormMachine.Kind.MIST;
            int i = (paired ? StormMachine.Kind.MIX : k).ordinal();
            if (counts[k.ordinal()] == 0) result.add(k);
            else if (spare >= (paired ? 2 : 1) && pressure[i]>=5
                    && !stalled[i] && inventory.backlog(k) >= counts[i]*k.batchSize() + recent[i]) result.add(k);
        }
        var mix = StormMachine.Kind.MIX;
        var mist = StormMachine.Kind.MIST;
        if (local.contains(mix) != local.contains(mist)) {
            var missing = local.contains(mix) ? mist : mix;
            if (!result.contains(missing)) result.addFirst(missing);
        } else if (result.contains(mix) != result.contains(mist)) {
            result.remove(mix);
            result.remove(mist);
        }
        var glass = StormMachine.Kind.GLASS_LINE;
        if (counts[mix.ordinal()]>0 && counts[mist.ordinal()]>0 && result.remove(glass)) result.addFirst(glass);
        return result;
    }

    // Keep completed sites for re-entry while this storm is alive. Only changes
    // to the visible set cross the network, including the pre-crew drilling phase.
    record Well(int id, Vec3 bottom, Vec3 mouth, float radius) {
        boolean visible(Vec3 center, double range, boolean drilling) {
            double dx = mouth.x - center.x, dz = mouth.z - center.z, reach = range + radius;
            return drilling || dx*dx + dz*dz <= reach*reach;
        }

        Frame message(StormIdentity identity, boolean open) {
            return new Frame(identity, id, open ? SHAFT_OPEN : SHAFT_CLOSE, null, bottom, mouth,
                    bottom, 0, radius, 0, 1, false, List.of());
        }
    }
    private StormIdentity wellIdentity;
    private final Map<Integer, Well> wells = new LinkedHashMap<>();
    private final Set<Integer> visibleWells = new LinkedHashSet<>();
    private final Set<Integer> drilling = new HashSet<>();

    private void publishWells(StormIdentity identity, Vec3 center, int population, Consumer<Frame> send) {
        double range = AllayStormData.vortexRadius(population);
        for (Well well : wells.values()) {
            boolean visible = well.visible(center, range, drilling.contains(well.id));
            if (visible ? visibleWells.add(well.id) : visibleWells.remove(well.id))
                send.accept(well.message(identity, visible));
        }
    }

    // A stop followed by a new summon can happen between two level ticks.
    // Detach the old crew before its reservation table is reused. Already
    // launched projectiles and queued impacts finish independently.
    void stopStorm(StormIdentity identity, BitSet reserved, Consumer<Frame> send) {
        work().producers.remove(this);
        retryMountain = 0;
        chains.reset();
        Arrays.fill(pressure,0);
        active.removeIf(site -> {
            if (site.phase == LAUNCH || site.phase == IMPACT
                    || site.phase == CARRY && site.body.impact != null) {
                site.releaseCrew(reserved, (member, point, margin) -> {});
                return false;
            }
            site.end(identity, reserved, (member, point, margin) -> {}, send);
            return true;
        });
        lastRestore = Long.MIN_VALUE;
    }

    void unload() {
        chains.reset();
        Arrays.fill(pressure,0);
        work().producers.remove(this);
        if (scan != null) scan.cancel(false);
        for (Site site : active) {
            if (site.surfaceTask != null) site.surfaceTask.cancel(false);
            if (site.routeTask != null) site.routeTask.cancel(false);
            if (site.sphere != null) site.sphere.cancel();
            site.cancelWorkers();
            site.closeChases();
            if (site.body != null) {
                site.body.ignoreStaticTerrain(false);
                site.body.control = null;
                site.body.armed = false;
                // Keep the persistent Sable ticket until landing or cancellation.
                if (site.phase < LIFT || site.phase == IMPACT) site.body.retain(false);
            }
            site.closeTickets();
            site.releaseReservation();
        }
        if (CreateManaIndustry.SABLE_ACTIVE) StormGeodeSable.unload(level);
        active.clear();
        lastRestore = Long.MIN_VALUE;
        wells.clear(); visibleWells.clear(); drilling.clear();
    }

    void terrainChanged(BlockPos pos) {
        for (Site site : active) {
            if (site.body == null && !site.assembling && site.footprint.contains(pos.asLong())) site.modified.add(pos.immutable());
            if (site.factory != null && site.body.owns(pos)) site.factory.changed(pos);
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
        if (CreateManaIndustry.SABLE_ACTIVE) StormGeodeSable.stop(server);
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

    // Encode the actual container centre or the rigid air seat relative to the plot anchor.
    boolean dispatch(UUID body, StormArrival.Dispatch task) {
        if (synced.isEmpty() && task.role != StormArrival.Role.CRANK || task.generation != 0 || task.member < 0 || task.member >= 131072) return false;
        Vec3 p = task.target();
        for (double v : new double[]{p.x, p.y, p.z})
            if (v < -512 || v >= 512 || v * 64 != Math.rint(v * 64)) return false;
        for (var site : active) if (site.phase == CARRY && site.orbitReady && site.target == null && site.body.id().equals(body)) {
            for (var other : active) for (var job : other.workers.values())
                if (job.member == task.member) return false;
            int rank = site.members.length;
            while (site.workers.containsKey(rank)) rank++;
            if (rank >= MAX_SEATS) return false;
            task.elect(nearest(synced, site.body.transform(Vec3.atLowerCornerOf(site.body.plotAnchor()).add(task.localPort))));
            task.generation = ++site.workerGeneration;
            site.workers.put(rank, task);
            site.workerChange(rank, task, CHASE);
            return true;
        }
        return false;
    }

    void ready(UUID observer, List<Arrival> arrivals) {
        for (Arrival arrival : arrivals) for (Site site : active) {
            if (site.id != arrival.id() || site.revision != arrival.revision() || site.members == null
                    || site.phase != GATHER && site.phase != CARRY) continue;
            if (!observer.equals(site.elected) && site.workers.isEmpty()) continue;
            var bits = BitSet.valueOf(arrival.seats());
            if (bits.length() <= site.members.length || site.phase == CARRY && site.validWorkerBits(bits)) {
                if (site.phase == CARRY) {
                    for (var entry : site.workers.entrySet())
                        entry.getValue().report(observer, bits.get(entry.getKey()));
                    bits.and(site.chasing);
                }
                else for (int rank = bits.nextSetBit(0); rank >= 0; rank = bits.nextSetBit(rank + 1)) {
                    if (site.members[rank] < 0) bits.clear(rank);
                }
                if (observer.equals(site.elected)) site.report = bits;
            }
            break;
        }
    }

    void dead(int member, BitSet reserved) {
        for (Site site : active) if (site.members != null) for (int rank = 0; rank < site.members.length; rank++) {
            if (site.members[rank] != member) continue;
            site.vacate(rank, reserved);
            return;
        }
    }

    // Replace a slow observer's outstanding delta chain with the current complete roster.
    Frame currentRoster(StormIdentity identity, int id) {
        for (Site site : active) if (site.id == id && site.members != null && site.phase == CARRY)
            return site.frame(identity, site.phase, site.center(), 0, false);
        return null;
    }

    void snapshot(StormIdentity identity, Consumer<Frame> send) {
        for (int id : visibleWells) send.accept(wells.get(id).message(identity, true));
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

    private long lastRestore = Long.MIN_VALUE;

    // Before outer flights and attack draws reserve members. Late Sable loads
    // also go through the periodic reconciliation below.
    void resumeFlights(AllayStormData storm, Vec3 center, BitSet reserved, IntSupplier ids, Consumer<Frame> send) {
        resumeFlights(storm,center,reserved,ids,send,(member,point,margin)->{});
    }

    void resumeFlights(AllayStormData storm, Vec3 center, BitSet reserved, IntSupplier ids, Consumer<Frame> send,
                       StormMemberReturns.Release release) {
        long now = level.getGameTime();
        if (lastRestore == now || (lastRestore != Long.MIN_VALUE && now % 20 != 0)) return;
        if (!available()) return;
        boolean recruiting = now % 20 == 0 && storm.aliveCount() >= StormAttackKind.GEODE.minMembers();
        restore(center, now, ids, recruiting, storm, reserved, send, release);
    }

    private void restore(Vec3 center, long now, IntSupplier ids, boolean recruiting,
                         AllayStormData storm, BitSet reserved, Consumer<Frame> send, StormMemberReturns.Release release) {
        lastRestore = now;
        var saved = data();
        StormGeodeSable.reconcile(level, saved);
        if (inventory != null) inventory.receipts().values().removeIf(id -> !saved.bodies.containsKey(id));
        var inUse = new HashSet<UUID>();
        for (Site site : active) if (site.body != null) inUse.add(site.body.id());
        for (var entry : List.copyOf(saved.bodies.entrySet())) {
            if (inUse.contains(entry.getKey()) || !entry.getValue().dimension().equals(level.dimension().location())) continue;
            var body = StormGeodeSable.find(level, entry.getKey());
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
            if (round != Round.NATURAL && inventory != null && storm.active
                    && !inventory.reconcile(tag.getCompound("Build"),body.id(),StormIdentity.of(level,storm).epoch())) {
                body.remove();
                saved.remove(entry.getKey());
                continue;
            }
            long expires = tag.getLong("FlightUntil");
            if (expires > now) {
                // A loaded flight or its queued impact already has a controller.
                if (body.armed || body.impact != null) continue;
                var site = recovered(entry.getValue().origin(), body, tag, ids);
                site.phase = LAUNCH;
                site.launched = expires - FLIGHT_TIMEOUT;
                if (round == Round.NATURAL) body.armed = true;
                else {
                    site.round = round;
                    site.radius = 4.5;
                    if (round == Round.MOUNTAIN) {
                        site.mountain = BlockPos.of(tag.getLong("Mountain"));
                    }
                    site.armSphere();
                }
                active.add(site);
                continue;
            }
            if (expires != 0) {
                tag.remove("FlightUntil");
                body.persist(tag);
                body.retain(false);
            }
            if (round != Round.NATURAL) continue;
            if (tag.contains(StormGeodeFlight.KEY)) {
                if (body.control != null || body.impact != null) continue;
                var identity = StormIdentity.of(level, storm);
                var flight = storm.active ? StormGeodeFlight.load(tag.getCompound(StormGeodeFlight.KEY), identity.epoch()) : null;
                if (flight != null) {
                    var site = recovered(entry.getValue().origin(), body, tag, ids);
                    site.resume(flight, storm, center, identity, reserved, send, release);
                    active.add(site);
                    continue;
                }
                tag.remove(StormGeodeFlight.KEY);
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
            active.add(recovered(entry.getValue().origin(), body, tag, ids));
        }
    }

    private Site recovered(BlockPos origin, StormGeodeSable.Body body, CompoundTag tag, IntSupplier ids) {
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
        int free = naturalSlots();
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
        if (naturalSlots() == 0) return false;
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
        StormFactory factory;
        final BitSet factorySeats = new BitSet();
        final Set<BlockPos> modified = new HashSet<>();
        boolean assembling, seatsChecked;

        void initFactory(boolean fresh) {
            var shell = new ArrayList<BlockPos>(shape.size());
            for (long key : shape.keySet()) shell.add(plotPos(BlockPos.of(key)));
            factory = new StormFactory(level, body, shell);
            if (fresh) {
                for (var p : shell) {
                    var source = origin.offset(p.subtract(anchor()));
                    if (!modified.contains(source) && StormGeodeSeed.material(level.getBlockState(p)) == shape.get(source.asLong()))
                        factory.natural.add(p);
                }
                factory.save();
            }
        }

        void blockSeats(Set<BlockPos> blocked, BitSet reserved, StormMemberReturns.Release release) {
            for (int i = 0; i < members.length; i++) {
                var pos = anchor().offset(BlockPos.containing(seats.get(i).local()));
                if (blocked.contains(pos)) {
                    factorySeats.set(i);
                    if (members[i] >= 0) {
                        int member = members[i];
                        vacate(i,reserved);
                        release.accept(member,body.transform(Vec3.atCenterOf(pos)),2);
                    }
                } else if (factorySeats.get(i) && level.getBlockState(pos).isAir()) {
                    factorySeats.clear(i);
                    if (members[i] < 0 && !vacancies.contains(i)) vacancies.add(i);
                }
            }
            seatsChecked = true;
            vacancies.removeIf(factorySeats::get);
        }

        void produce(AllayStormData storm, BitSet reserved, StormMemberReturns.Release release,
                     StormIdentity identity, Consumer<Frame> send, List<StormMachine.Kind> wanted) {
            if (factory == null) initFactory(false);
            var plan = factory.plan(wanted);
            if (!plan.isEmpty()) {
                var blocked = new HashSet<>(factory.locked);
                for (var machine : plan) blocked.addAll(machine.occupied());
                factory.build(plan, () -> {
                    blockSeats(blocked,reserved,release);
                    publishRoster(identity,send);
                });
                blockSeats(factory.locked,reserved,release);
            }
            if (level.getGameTime() % 5 == 0)
                factory.recruit(storm,reserved,release,task -> dispatch(body.id(),task));
        }

        Round round = Round.NATURAL;
        StormSphere sphere;
        BlockPos mountain;
        int waiting;

        boolean canFire() {
            return phase==CARRY && orbitReady && target==null && body.impact==null && !body.removed();
        }

        int capabilities() {
            if (factory==null) return 0;
            int mask=0;
            for (var m : factory.machines) {
                mask|=1 << m.kind.ordinal();
                if (m.kind==StormMachine.Kind.GLASS_LINE && !m.overloaded && !m.waitingForCrew) mask|=POWERED_LINE;
            }
            return (mask & MIX_AND_MIST)==MIX_AND_MIST ? mask | REFINERY : mask;
        }

        private ServerPlayer playerTarget(AllayStormData storm,Vec3 core) {
            if (round!=Round.PLAYER || !(level.getPlayerByUUID(target) instanceof ServerPlayer player)
                    || !player.isAlive() || player.isSpectator() || player.isCreative()
                    || !level.canSeeSky(player.blockPosition()) || !StormAttackKind.GEODE.withinRange(
                    player.getX(),player.getZ(),core.x,core.z,storm.count)) return null;
            return player;
        }

        boolean staffSphere(AllayStormData storm, BitSet reserved) {
            if (!sphere.reserve()) return false;
            int n = seats.size(), loaded = sphere.materials.size();
            var ordinary = StormAttackMembers.selectExact(storm.count,storm.dead,reserved,n-loaded,id+revision);
            if (ordinary.length != n-loaded) { sphere.cancel(); return false; }
            members = new int[n];
            generations = new int[n];
            removedMembers = new int[n];
            Arrays.fill(removedMembers,-1);
            reachable.set(0,n);
            for (int i=0;i<n;i++) assign(i,i<loaded ? sphere.materials.get(i).member() : ordinary[i-loaded],reserved);
            return true;
        }

        private boolean gatherSphere(AllayStormData storm, Vec3 core, BitSet reserved, StormMemberReturns.Release release,
                                     StormIdentity identity, Consumer<Frame> send) {
            if (++waiting > (round==Round.PLAYER ? PLAYER_GATHER_TIMEOUT : GATHER_TIMEOUT)) {
                stats.count(StormAttackStats.Reason.GATHER_TIMEOUT);
                return false;
            }
            Vec3 feet;
            if (round == Round.PLAYER) {
                var player=playerTarget(storm,core);
                if (player==null) return false;
                feet=player.position();
            } else {
                if (navigation == null || !mountain.equals(navigation.mountain()) || !level.hasChunkAt(mountain)
                        || level.getBlockState(mountain).getCollisionShape(level,mountain).isEmpty()) return false;
                feet = Vec3.atBottomCenterOf(mountain.above());
            }
            elect(synced);
            if (!sphere.valid() || Arrays.stream(members).anyMatch(id -> id<0 || storm.dead.get(id))) {
                releaseCrew(reserved,(id,point,margin) -> {});
                if (!staffSphere(storm,reserved)) return false;
            }
            publishRoster(identity,send);
            if (elected == null || !crewReady(StormArrival.live(report,reachable,members,storm.dead).cardinality(),seats.size()))
                return true;
            if (data().bodies.size()+work().reserved > ServerConfig.stormGeodeMaxSublevels
                    || !StormGeodeSable.space(level,origin)) return false;
            var shot = StormGeodeSable.trajectory(level,naturalCenter,feet);
            if (shot == null) return false;
            var ledger = sphere.manifest(identity.epoch());
            launched = level.getGameTime();
            try {
                body = StormGeodeSable.sphere(level,naturalCenter);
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
            if (round == Round.MOUNTAIN) storm.hands.mountainCooldown = 200;
            armSphere();
            releaseCrew(reserved,release);
            send.accept(frame(identity,LAUNCH,center(),0,false));
            stats.count(StormAttackStats.Reason.LAUNCHED);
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

        int id;
        final int shaftId; // Crew replacements can change id without moving the shaft.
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
        Vec3 shaft, approach, stormCenter;
        double radius, shaftRadius;
        float stormRadius;
        int[] members, generations, removedMembers;
        long[] chaseUntil;
        final BitSet occupied = new BitSet(), reachable = new BitSet(), chasing = new BitSet();
        final BitSet changedRanks = new BitSet();
        final ArrayDeque<Integer> vacancies = new ArrayDeque<>();
        UUID elected;
        final Map<Integer, StormArrival.Dispatch> workers = new HashMap<>();
        final Map<Integer, Seat> workerChanges = new HashMap<>();
        int workerGeneration;
        boolean fullRoster, cranksDirty;

        boolean validWorkerBits(BitSet bits) {
            for (int i = bits.nextSetBit(members.length); i >= 0; i = bits.nextSetBit(i + 1))
                if (!workers.containsKey(i)) return false;
            return true;
        }

        private void elect(Set<UUID> observers) {
            UUID next = nearest(observers, center());
            if (Objects.equals(elected, next)) return;
            elected = next;
            report.clear();
            fullRoster = rosterDirty = true; // new revision even on A -> B -> A
        }

        void workerChange(int rank, StormArrival.Dispatch task, int state) {
            workerChanges.put(rank, task.assignment(rank, state));
            rosterDirty = true;
        }

        void cancelWorkers() {
            if (workers.isEmpty()) return;
            var pending = List.copyOf(workers.values());
            workers.clear();
            for (var task : pending) task.work.finish(StormArrival.Result.INVALID, task.member, null, null);
        }

        void advanceWorkers(AllayStormData storm) {
            if (workers.isEmpty()) return;
            var origin = Vec3.atLowerCornerOf(body.plotAnchor());
            for (var it = workers.entrySet().iterator(); it.hasNext();) {
                var entry = it.next();
                var task = entry.getValue();
                boolean live = (task.attached || target == null && orbitReady) && task.member < storm.count && (!storm.dead.get(task.member)
                        || task.hidden() && storm.paused.get(task.member));
                if (task.attached && live && task.work.valid()) continue;
                Vec3 port = synced.isEmpty() ? null : body.transform(origin.add(task.localPort));
                if (task.elect(port == null ? null : nearest(synced, port))) fullRoster = rosterDirty = true;
                // Storage bits certify range at the post-collision position. Independently
                // check that the authored access point still belongs to this port.
                Vec3 seat = task.seated ? body.transform(origin.add(task.localSeat)) : null;
                StormArrival.Result result;
                if (synced.isEmpty() && task.role==StormArrival.Role.CRANK) {
                    result=live && task.work.valid() && task.localSeat.distanceToSqr(task.localPort)<=1.0000001
                            ? StormArrival.Result.ARRIVED : StormArrival.Result.INVALID;
                    if (result==StormArrival.Result.ARRIVED) task.generation=++workerGeneration;
                } else if (task.transfer!=null) {
                    long now=level.getGameTime();
                    var motion=task.transfer;
                    if (!live || !task.work.valid() || !body.clearEntry(origin.add(motion.position(task.localSeat,now-1)),
                            origin.add(motion.position(task.localSeat,now)))) {
                        result=StormArrival.Result.INVALID;
                    } else if (now < motion.start()+motion.duration(task.localSeat)) continue;
                    else result=StormArrival.Result.ARRIVED;
                } else result=task.advance(live,seat,port);
                if (result==StormArrival.Result.ARRIVED && task.entry!=null && task.transfer==null && !synced.isEmpty()) {
                    // The GPU receipt confirms the exterior point only. Bind power
                    // after the short rigid leg, never persist a partial transfer.
                    task.transfer=new Entry(task.entry,level.getGameTime());
                    task.generation=++workerGeneration;
                    task.seated=false;
                    workerChange(entry.getKey(),task,OCCUPIED);
                    continue;
                }
                if (result == StormArrival.Result.WAITING) continue;
                if (result == StormArrival.Result.ARRIVED && task.work.attach(task.member)) {
                    task.transfer = null;
                    task.attached = true;
                    if (task.role == StormArrival.Role.CRANK) cranksDirty = true;
                    workerChange(entry.getKey(), task, task.hidden() ? RELEASED : OCCUPIED);
                    continue;
                }
                if (result == StormArrival.Result.TIMEOUT && task.retry(++workerGeneration)) {
                    workerChange(entry.getKey(), task, CHASE);
                    continue;
                }
                if (!task.hidden()) workerChange(entry.getKey(), task, RELEASED);
                it.remove();
                if (task.attached && task.role == StormArrival.Role.CRANK) cranksDirty = true;
                task.work.finish(result, task.member, seat, port);
            }
        }

        BitSet report = new BitSet();
        List<CarrySeat> seats;
        CrewLayout crew;
        CompletableFuture<List<CarrySeat>> surfaceTask;
        CompletableFuture<List<List<Integer>>> routeTask;
        List<List<Integer>> routes;
        AABB routeBounds;
        int routeRevision, calculatedRevision, revision = 1;
        long nextCheck, motionStarted, launched, excavatedAt, gatherStarted;
        long lastOrbitReadyTick = -1;
        int phase, publishedPhase, stormCount;
        boolean reservation, verified, excavated, closed, orbitReady, fired, finishing, crewDirty, refilling, rosterDirty;
        boolean waitingForCrew;
        boolean impactBodyHandled;

        Site(int id, BlockPos origin, Vec3 naturalCenter, Long2ByteOpenHashMap shape, int[] baseline, LongSet footprint) {
            this.id = id;
            this.shaftId = id;
            this.origin = origin;
            this.naturalCenter = naturalCenter;
            this.shape = shape;
            this.baseline = baseline;
            this.footprint = footprint;
        }

        Vec3 center() { return body == null ? naturalCenter : body.position(); }

        boolean advance(AllayStormData storm, Vec3 stormCenter, Set<UUID> observers, long now, StormIdentity identity,
                        BitSet reserved, StormMemberReturns.Release release, StormRings rings, IntSupplier ids,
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
            if (phase == LAUNCH) {
                if (fired) {
                    fired = false;
                    if (inventory!=null && round==Round.NATURAL) {
                        cancelWorkers();
                        new StormRecovery(inventory,members).collect(body.blockEntities());
                    }
                    releaseCrew(reserved, release);
                    send.accept(frame(identity, LAUNCH, center(), 0, false));
                }
                if (body.impact != null && !finishing) impact(identity, send);
                return finishing || now - launched <= FLIGHT_TIMEOUT;
            }
            if (phase == CARRY && body.impact != null) {
                phase = IMPACT;
                cancelWorkers();
                send.accept(frame(identity, END, center(), 0, false));
                impact(identity, send);
                releaseCrew(reserved, release);
                return true;
            }
            if (sphere != null && phase == GATHER) {
                // No observer can report arrivals. Do not pin a departed player's cargo indefinitely.
                if (round==Round.PLAYER && observers.isEmpty()) return false;
                elect(observers);
                return storm.aliveCount() >= StormAttackKind.GEODE.minMembers();
            }
            if (phase == 0) return excavate(storm, now, identity, reserved, rings, send);
            if (phase == GATHER || phase == CARRY) elect(observers);
            if (phase == GATHER) {
                if (now - gatherStarted > GATHER_TIMEOUT) return false;
                if (waitingForCrew) {
                    int available = StormAttackMembers.available(storm.count, storm.dead, reserved);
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
                            && !crewReady(StormAttackMembers.available(storm.count, storm.dead, reserved), reachable.cardinality())) {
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
                    assembling = true;
                    try {
                        body = StormGeodeSable.assemble(level, origin, latest.blocks());
                    } finally {
                        assembling = false;
                    }
                    data().add(body.id(), level.dimension().location(), origin);
                    saveBody(0);
                    initFactory(true);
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
            if (factory == null && body != null && body.data().contains("Machines")) initFactory(false);
            if (factory != null) {
                int previous = factory.machines.size();
                factory.validate();
                if (members != null && (previous != factory.machines.size()
                        || !seatsChecked && !factory.locked.isEmpty()))
                    blockSeats(factory.locked,reserved,release);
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
                for (int rank = 0; rank < members.length; rank++) if (members[rank] < 0 && !factorySeats.get(rank)) vacancies.addLast(rank);
                rosterDirty = true;
                publishRoster(identity, send);
            }
            if (observers.isEmpty()) fillUnobserved(storm, reserved);
            else fillCarry(storm, reserved, now, identity, send);
            if (observers.isEmpty() && factory != null && orbitReady && target == null && now % 5 == 0
                    && storm.active && level.isLoaded(anchor()))
                factory.recruit(storm,reserved,release,task -> dispatch(body.id(),task),true);
            advanceWorkers(storm);
            if (cranksDirty && factory != null) {
                body.data().getCompound(StormGeodeFlight.KEY).put("Cranks",factory.crankRoster());
                cranksDirty = false;
            }
            if (factory != null) factory.power();
            publishRoster(identity, send);
            if (orbitReady) {
                if (lastOrbitReadyTick < 0 || now % 20 == 0)
                    body.data().getCompound(StormGeodeFlight.KEY).putLong("LastReady", now);
                lastOrbitReadyTick = now;
            }
            return !orbitExpired(now, motionStarted, lastOrbitReadyTick);
        }


        private boolean excavate(AllayStormData storm, long now, StormIdentity identity,
                                 BitSet reserved, StormRings rings, Consumer<Frame> send) {
            if (excavated && now - excavatedAt > GATHER_TIMEOUT) return false;
            if (now < nextCheck || shape.isEmpty()) return true;
            nextCheck = now + 4;
            if (shaft == null && !defineShaft()) return false;
            int available = StormAttackMembers.available(storm.count, storm.dead, reserved);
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
            members = new int[seats.size()];
            Arrays.fill(members, -1);
            generations = new int[seats.size()];
            removedMembers = new int[seats.size()];
            Arrays.fill(removedMembers, -1);
            chaseUntil = new long[seats.size()];
            occupied.clear();
            reachable.clear();
            changedRanks.clear();
            routes = null;
            phase = GATHER;
            gatherStarted = now;
            rosterDirty = true;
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

        private boolean prepareRoutes(BitSet reserved) {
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
                Vec3 local = Vec3.atLowerCornerOf(anchor()).add(seat.local);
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

        private void fillGather(AllayStormData storm, BitSet reserved, long now) {
            if (now % 20 != 0 && !rosterDirty) return;
            int missing = 0;
            for (int rank = reachable.nextSetBit(0); rank >= 0; rank = reachable.nextSetBit(rank + 1))
                if (members[rank] < 0) missing++;
            if (missing == 0) return;
            var fresh = StormAttackMembers.selectExact(storm.count, storm.dead, reserved, missing, id ^ (int) now);
            int index = 0;
            for (int rank = reachable.nextSetBit(0); rank >= 0 && index < fresh.length;
                 rank = reachable.nextSetBit(rank + 1)) {
                if (members[rank] < 0) assign(rank, fresh[index++], reserved);
            }
        }

        private void fillUnobserved(AllayStormData storm, BitSet reserved) {
            if (occupied.cardinality() + factorySeats.cardinality() == members.length) return;
            closeChases();
            int missing = 0;
            for (int rank = 0; rank < members.length; rank++) {
                if (factorySeats.get(rank)) continue;
                if (members[rank] < 0) missing++;
                else if (!occupied.get(rank)) {
                    occupied.set(rank);
                    changedRanks.set(rank);
                    rosterDirty = true;
                }
            }
            if (missing == 0) return;
            int available = StormAttackMembers.available(storm.count, storm.dead, reserved);
            if (available == 0 || phase == GATHER && available < missing) return;
            var fresh = StormAttackMembers.selectExact(storm.count, storm.dead, reserved, missing, id ^ storm.stormSeed);
            int index = 0;
            for (int rank = 0; rank < members.length && index < fresh.length; rank++) {
                if (members[rank] >= 0 || factorySeats.get(rank)) continue;
                assign(rank, fresh[index++], reserved);
                occupied.set(rank);
            }
            vacancies.removeIf(rank -> members[rank] >= 0);
        }

        private void fillCarry(AllayStormData storm, BitSet reserved,
                               long now, StormIdentity identity, Consumer<Frame> send) {
            if (chasing.isEmpty() && vacancies.isEmpty()) return;
            var confirmed = StormArrival.live(report, chasing, members, storm.dead);
            for (int rank = chasing.nextSetBit(0); rank >= 0; rank = chasing.nextSetBit(rank + 1)) {
                if (confirmed.get(rank)) {
                    finishChase(rank);
                    occupied.set(rank);
                    changedRanks.set(rank);
                    rosterDirty = true;
                } else if (now >= chaseUntil[rank]) {
                    vacate(rank, reserved);
                }
            }
            publishRoster(identity, send);
            ChaseBudget budget = work().chase;
            if (vacancies.isEmpty()) { budget.leave(this); return; }
            if (budget.deferIfFull(this)) return;
            int available = StormAttackMembers.available(storm.count, storm.dead, reserved);
            int count = budget.claim(this, Math.min(vacancies.size(), available));
            if (count == 0) return;
            int[] fresh = StormAttackMembers.selectExact(storm.count, storm.dead, reserved, count, id ^ (int) now);
            for (int member : fresh) {
                int rank = vacancies.removeFirst();
                assign(rank, member, reserved);
                chaseUntil[rank] = now + CHASE_TIMEOUT;
                chasing.set(rank);
            }
            for (int unused = fresh.length; unused < count; unused++) budget.release();
            if (vacancies.isEmpty()) budget.leave(this);
        }

        private void assign(int rank, int member, BitSet reserved) {
            members[rank] = member;
            reserved.set(member);
            generations[rank]++;
            changedRanks.set(rank);
            report.clear(rank);
            rosterDirty = true;
        }

        private void finishChase(int rank) {
            if (chasing.get(rank)) {
                chasing.clear(rank);
                chaseUntil[rank] = 0;
                work().chase.release();
            }
        }

        private void vacate(int rank, BitSet reserved) {
            finishChase(rank);
            if (members[rank] >= 0) {
                reserved.clear(members[rank]);
                removedMembers[rank] = members[rank];
                changedRanks.set(rank);
            }
            members[rank] = -1;
            occupied.clear(rank);
            report.clear(rank);
            if (phase == CARRY) vacancies.addLast(rank);
            rosterDirty = true;
        }

        private void closeChases() {
            if (!chasing.isEmpty()) {
                for (int rank = chasing.nextSetBit(0); rank >= 0; rank = chasing.nextSetBit(rank + 1))
                    finishChase(rank);
            }
            work().chase.leave(this);
        }

        private void publishRoster(StormIdentity identity, Consumer<Frame> send) {
            if (!rosterDirty) return;
            rosterDirty = false;
            if (phase == LIFT || phase == CARRY && (publishedPhase != CARRY || !changedRanks.isEmpty())) saveFlight(identity);
            revision++;
            boolean delta = phase == CARRY && publishedPhase == CARRY && !fullRoster;
            fullRoster = false;
            report.clear();
            // An already accepted worker receipt belongs to its Dispatch. A carrier
            // landing earlier this tick must not erase it before advanceWorkers.
            // Reassignment and observer changes invalidate it in retry/elect.
            send.accept(frame(identity, phase, center(), 0, false, delta));
            for (int rank = changedRanks.nextSetBit(0); rank >= 0; rank = changedRanks.nextSetBit(rank + 1))
                removedMembers[rank] = -1;
            changedRanks.clear();
            workerChanges.clear();
            publishedPhase = phase;
        }

        private void impact(StormIdentity identity, Consumer<Frame> send) {
            finishing = true;
            var retired = body.data();
            retired.remove(StormGeodeFlight.KEY);
            retired.remove("FlightUntil");
            retired.putBoolean("ImpactRetired",true);
            body.persist(retired);
            body.armed = false;
            var landing = body.impact;
            body.control = null;
            var blocks = body.blocks(true);
            int amethyst = 0;
            for (long key : shape.keySet()) {
                if (StormGeodeSeed.material(level.getBlockState(plotPos(BlockPos.of(key)))) != 3) continue;
                if (++amethyst == StormGeodeSeed.MAX_POWER_BLOCKS) break;
            }
            long media=0;
            if (round==Round.NATURAL) {
                var entities=body.blockEntities();
                if (inventory!=null) new StormRecovery(inventory,members).collect(entities);
                if (factory==null && retired.contains("Machines")) initFactory(false);
                media=StormRecovery.mediaBlocks(factory);
            }
            float power = StormGeodeSeed.power(amethyst+media);
            var impact = new StormBlast.BodyPlan(blocks, java.util.concurrent.ThreadLocalRandom.current().nextLong(), this::finishImpactBody, () -> {
                send.accept(frame(identity, IMPACT, landing, power, false));
                finishing = false;
                closed = true;
            }, round == Round.NATURAL, body::owns);
            boolean[] accepted = new boolean[1];
            var commit = StormBlast.impactNow(level, landing, power,
                    pos -> !StormGeodeSable.inPlot(level, pos) && !naturalBlock(pos), impact, result -> {
                        accepted[0] = result.accepted();
                        if (closed) return;
                        if (body.removed()) forgetImpactBody();
                        finishing = false;
                        closed = true;
                    });
            if (round == Round.MOUNTAIN) carving = commit;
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

        private void physics(StormGeodeSable.Step step) {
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

        private boolean launch(StormGeodeSable.Step step, ServerPlayer player, Vec3 at, Vec3 currentVelocity) {
            Vec3 feet = player.position();
            if (!StormAttackKind.GEODE.withinRange(feet.x, feet.z, stormCenter.x, stormCenter.z, stormCount))
                return false;
            var bounds = body.bounds();
            var aim = feet.add(0, Math.max(1, at.y - bounds.minY + .25), 0);
            var terrain = new StormGeodeBallistics(level, at, bounds, feet, FLIGHT_TIMEOUT / 20.0);
            var shot = StormGeodeBallistics.select(at, aim, feet, step.gravity, step.drag, step.dt, terrain::firstContact);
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
                extent = Math.max(extent, Math.hypot(at.x - shaft.x, at.z - shaft.z));
                height = Math.max(height, at.y);
                low = Math.min(low, at.y);
                if (body == null) roof.merge(BlockPos.asLong(pos.getX(), 0, pos.getZ()), pos.getY(), Math::max);
            }
            if (!Double.isFinite(height)) return false;
            shaftRadius = extent + 1.3;
            radius = Math.hypot(extent + 1, Math.max(height - shaft.y, shaft.y - low) + 1);
            approach = new Vec3(shaft.x, height + 1.5, shaft.z);
            return true;
        }

        private final Map<Long, Integer> roof = new HashMap<>();
        private final Map<Long, BlockPos> frontier = new HashMap<>();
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
            return new ArrayList<>(frontier.values());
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

        private void resume(StormGeodeFlight flight, AllayStormData storm, Vec3 center, StormIdentity identity,
                            BitSet reserved, Consumer<Frame> send, StormMemberReturns.Release release) {
            phase = flight.phase();
            motionStarted = Math.min(level.getGameTime(), flight.started());
            shaft = flight.shaft();
            approach = flight.mouth();
            radius = flight.radius();
            shaftRadius = flight.shaftRadius();
            orbit = flight.orbit();
            stormCenter = center;
            stormCount = storm.count;
            stormRadius = AllayStormData.vortexRadius(storm.count);
            seats = flight.seats();
            occupied.or(flight.reserve(storm.count, storm.dead, reserved));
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
            body.armed = phase == CARRY;
            body.control = this::physics;
            lastOrbitReadyTick = body.data().getCompound(StormGeodeFlight.KEY).getLong("LastReady");
            publishedPhase = phase;
            if (phase == CARRY && body.data().contains("Machines")) {
                initFactory(false);
                var flightTag = body.data().getCompound(StormGeodeFlight.KEY);
                factory.restoreCranks(flightTag.getList("Cranks",10),storm,reserved,release,task -> {
                    task.generation = ++workerGeneration;
                    workers.put(members.length + workers.size(),task);
                },MAX_SEATS-members.length);
                flightTag.put("Cranks",factory.crankRoster());
                factory.power();
            }
            send.accept(frame(identity, phase, center(), 0, true));
        }

        private void saveFlight(StormIdentity identity) {
            var tag = body.data();
            if (phase != publishedPhase) {
                int[] crew = new int[members.length];
                for (int i = 0; i < crew.length; i++) crew[i] = occupied.get(i) ? members[i] : -1;
                var flight = new StormGeodeFlight(phase, motionStarted, shaft, approach, shaftRadius, radius,
                        orbit, seats, crew).save(identity.epoch());
                flight.putLong("LastReady", lastOrbitReadyTick);
                tag.put(StormGeodeFlight.KEY, flight);
            } else {
                // The live NBT array belongs to this body. Only changed lanes need updating.
                int[] crew = tag.getCompound(StormGeodeFlight.KEY).getIntArray("Crew");
                for (int i = changedRanks.nextSetBit(0); i >= 0; i = changedRanks.nextSetBit(i + 1))
                    crew[i] = occupied.get(i) ? members[i] : -1;
            }
            body.persist(tag);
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
            tag.remove(StormGeodeFlight.KEY);
            tag.putLong("FlightUntil", flightUntil);
            body.persist(tag);
        }

        Frame frame(StormIdentity identity, int phase, Vec3 point, float power, boolean initial) {
            return frame(identity, phase, point, power, initial, false);
        }

        private Frame frame(StormIdentity identity, int phase, Vec3 point, float power, boolean initial, boolean delta) {
            var assignments = new ArrayList<Seat>();
            if (phase <= CARRY && members != null) for (int rank = delta ? changedRanks.nextSetBit(0) : 0;
                    rank >= 0 && rank < members.length; rank = delta ? changedRanks.nextSetBit(rank + 1) : rank + 1) {
                var seat = seats.get(rank);
                if (members[rank] >= 0) {
                    int state = occupied.get(rank) ? OCCUPIED : phase == CARRY ? CHASE : APPROACH;
                    var route = phase == GATHER && routes != null ? routes.get(rank) : null;
                    assignments.add(new Seat(members[rank], seat.local, seat.sector, rank, generations[rank],
                            state, route == null ? List.of() : route));
                } else if (delta && removedMembers[rank] >= 0) {
                    assignments.add(new Seat(removedMembers[rank], seat.local, seat.sector, rank,
                            generations[rank], RELEASED, List.of()));
                }
            }
            if (phase == CARRY && delta) assignments.addAll(workerChanges.values());
            if (phase == CARRY && !delta) for (var entry : workers.entrySet()) {
                var task = entry.getValue();
                if (task.hidden()) continue;
                assignments.add(task.assignment(entry.getKey(), task.attached ? OCCUPIED : CHASE));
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
                    List.copyOf(assignments));
        }

        private void releaseCrew(BitSet reserved, StormMemberReturns.Release release) {
            cancelWorkers();
            if (sphere != null) sphere.cancel();
            closeChases();
            if (members == null) return;
            Vec3 from = center();
            for (int member : members) if (member >= 0) {
                if (sphere != null && sphere.stock.holds(member) || inventory!=null && inventory.holds(member)) continue;
                reserved.clear(member);
                release.accept(member, from, 2);
            }
            members = null;
            report.clear();
            vacancies.clear();
            occupied.clear();
        }

        private void end(StormIdentity identity, BitSet reserved, StormMemberReturns.Release release, Consumer<Frame> send) {
            closed = true;
            if (surfaceTask != null) surfaceTask.cancel(false);
            if (routeTask != null) routeTask.cancel(false);
            if (!refilling) closeTickets();
            releaseReservation();
            if (!impactBodyHandled && body != null && !body.removed()) settleBody();
            if (phase > 0 && phase != IMPACT) send.accept(frame(identity, END, center(), 0, false));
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
            if (sphere != null) work().building--;
            work().reserved--;
            reservation = false;
        }
    }
}

