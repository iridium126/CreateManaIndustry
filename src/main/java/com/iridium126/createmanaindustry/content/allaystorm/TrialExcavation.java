package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.Vec3;

/** One server-thread job per storm. The only durable pre-flight state is a pointer to
 * the real start: after reload all ownership, clearance and resource checks run again. */
final class TrialExcavation implements StormBlast.Worksite {
    static final int MEMBERS = 32768;
    private static final int MAX_CHUNKS = 324, IDLE = 16000;
    private static final long ABSORB_STALL = 200;
    private static final int ABSORB_LIMIT = 128, ABSORB_BUDGET = 64;
    private static final TicketType<UUID> TICKET = TicketType.create("cmi_trial", UUID::compareTo);
    private static final int MAX_STRIKES = 2;
    private final UUID ticket = UUID.randomUUID();
    private final LinkedHashSet<ChunkPos> needed = new LinkedHashSet<>();
    private final List<ChunkPos> held = new ArrayList<>();
    private final ServerLevel level;
    private final Executor workers;
    final StormStructureData.Dig dig;
    private StructureStart start;
    private final ArrayList<TrialLayout.Piece> pieces = new ArrayList<>();
    private CompletableFuture<TrialLayout> index;
    private Iterator<Long2ObjectMap.Entry<TrialLayout.Expected>> cells;
    private CompletableFuture<TrialChamberGeometry> projection;
    private CompletableFuture<List<TrialChamberGeometry.Exterior>> seating;
    private final List<Strike> rounds = new ArrayList<>();
    private final LongOpenHashSet drilling = new LongOpenHashSet();
    private final LongOpenHashSet absorbed = new LongOpenHashSet();
    private boolean absorbedDirty;
    private String reason;
    private record Miss(BlockPos point, long until) {}
    // A high physical contact can lie outside the voxel hull. Repeating that
    // vertical line after a cooldown hits the same lip even as the floor recedes.
    private final LongOpenHashSet contacts = new LongOpenHashSet();
    private final LongOpenHashSet obstructedDrops = new LongOpenHashSet();
    private final List<Miss> misses = new ArrayList<>();
    final int shaftId;
    StormProjectedShaft shaft;
    private int column, drillCursor, peak, lastRemaining, verifiedChunks;
    private int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
    private long progress, nextPlan, pausedAt;
    private boolean failed, closed, surveyed, fine, checking, moving, paused, suspended;
    private SphereStrikePlanner search;
    private SphereStrikePlanner.Target target;
    TrialLayout layout;
    TrialChamberGeometry quarry;
    int rim;
    boolean ready;

    TrialExcavation(ServerLevel level, StormStructureData.Dig dig, Executor workers,
                    int shaftId) {
        this.level = level;
        this.dig = dig;
        this.workers = workers;
        this.shaftId = shaftId;
        progress = level.getGameTime();
        for (long key : dig.absorbed()) absorbed.add(key);
        needed.add(new ChunkPos(dig.chunk()));
        StormBlast.protect(level, this);
    }

    static boolean eligible(AllayStormData storm, boolean available) {
        return available && storm.active && storm.aliveCount() >= MEMBERS;
    }

    // No locate command, biome replay, generation or synchronous getChunk on discovery.
    static StormStructureData.Dig discover(ServerLevel level, Vec3 center, long epoch, int cursor, long now) {
        var structure = TrialLayout.structure(level);
        if (structure == null) return null;
        int x = ((int) Math.floor(center.x) >> 4), z = ((int) Math.floor(center.z) >> 4);
        for (int n = cursor; n < cursor + 8; n++) {
            int slot = n % 289;
            var chunk = level.getChunkSource().getChunkNow(x + slot % 17 - 8, z + slot / 17 - 8);
            if (chunk == null) continue;
            var start = chunk.getStartForStructure(structure);
            if (!TrialLayout.valid(start, structure) || !start.getChunkPos().equals(chunk.getPos())) continue;
            var anchor = start.getBoundingBox().getCenter();
            if (!StormGeodeSeed.inRange(Vec3.atCenterOf(anchor), center)
                    || StormSableBodies.inPlot(level, anchor)) continue;
            return new StormStructureData.Dig(epoch, chunk.getPos().toLong(), now);
        }
        return null;
    }

    private boolean reject(String message) {
        reason = message;
        failed = true;
        return false;
    }

    String failure() { return reason == null ? "interrupted during " + status() : reason; }

    boolean tick(long now, StormRings rings, StormWarehouse warehouse) {
        if (failed || closed) return false;
        if (paused || suspended) return true;
        if (now - progress > IDLE) return reject("timeout " + status());
        long deadline = System.nanoTime() + (level.getServer().getAverageTickTimeNanos() > 42_000_000 ? 700_000 : 1_600_000);
        try {
            if (!loaded(deadline)) return !failed;
            if (quarry == null) return prepare(deadline);
            if (!surveyed) {
                if (!scan(deadline)) return !failed;
                surveyed = true;
                if (shaft == null) shaft = new StormProjectedShaft(quarry, rim + 2);
                lastRemaining = quarry.remaining();
                progress = now;
            }
            if (moving) return true;
            if (rounds.removeIf(Strike::done)) {
                search = null;
                target = null;
            }
            if (quarry.remaining() < lastRemaining) {
                progress = now;
                lastRemaining = quarry.remaining();
            }
            if (quarry.remaining() > 0 && quarry.remaining() <= ABSORB_LIMIT && rounds.isEmpty()
                    && now - progress > ABSORB_STALL && seating != null && seating.isDone() && absorbTrapped()) {
                progress = now;
                lastRemaining = quarry.remaining();
            }
            if (quarry.remaining() == 0 && drilling.isEmpty() && rounds.isEmpty()) {
                if (!checking) {
                    checking = true;
                    column = 0;
                    surveyed = false;
                } else if (seating.isDone()) {
                    if (!verifySeats(deadline)) return true;
                    ready = !seats.isEmpty();
                    if (!ready) return false;
                }
                return true;
            }
            if (seatCursor != 0) {
                seatCursor = 0;
                seats.clear();
                routes.clear();
            }
            if (ready) return false; // re-obstructed during gathering
            checking = false;
            if (System.nanoTime() >= deadline) return true;
            if (warehouse != null && warehouse.available() >= StormSphere.CELLS.size()
                    && rounds.size() < MAX_STRIKES && now >= nextPlan && target == null) {
                fine = false;
                plan(deadline);
            }
            if (rings.drillCapacity() > 0) {
                drill(rings, StormRingGeometry.EXCAVATION_PER_CHAMBER);
            }
            return !failed;
        } catch (RuntimeException invalid) {
            CreateManaIndustry.LOGGER.warn("Stopping trial excavation at {}", new ChunkPos(dig.chunk()), invalid);
            return false;
        }
    }

    private boolean loaded(long deadline) {
        if (needed.size() > MAX_CHUNKS) { failed = true; return false; }
        if (held.size() < needed.size()) {
            var it = needed.iterator();
            for (int i = 0; i < held.size(); i++) it.next();
            for (int i = 0; i < 2 && it.hasNext(); i++) {
                var pos = it.next();
                if (!level.getWorldBorder().isWithinBounds(pos)) { failed = true; return false; }
                level.getChunkSource().addRegionTicket(TICKET, pos, 0, ticket);
                held.add(pos);
            }
        }
        while (verifiedChunks < held.size()) {
            var pos = held.get(verifiedChunks);
            var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null || System.nanoTime() >= deadline) return false;
            verifiedChunks++;
        }
        return needed.size() == held.size();
    }

    private boolean prepare(long deadline) {
        if (start == null) {
            var pos = held.getFirst();
            var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null) return false;
            var vanilla = TrialLayout.structure(level);
            if (vanilla == null) return false;
            start = chunk.getStartForStructure(vanilla);
            if (!TrialLayout.valid(start, vanilla) || !pos.equals(start.getChunkPos())) return false;
        }
        if (index == null) {
            for (int n = 0; n < 8 && pieces.size() < start.getPieces().size(); n++) {
                int i = pieces.size();
                var piece = TrialLayout.read(level, start, i);
                if (piece == null) return reject("unsupported piece " + i);
                pieces.add(piece);
                var box = start.getPieces().get(i).getBoundingBox();
                int pad = TrialChamberGeometry.MARGIN + TrialChamberGeometry.APRON + 5; // outermost Sphere seat
                for (int x = (box.minX() - pad) >> 4; x <= (box.maxX() + pad) >> 4; x++)
                    for (int z = (box.minZ() - pad) >> 4; z <= (box.maxZ() + pad) >> 4; z++)
                        needed.add(new ChunkPos(x, z));
                if (System.nanoTime() >= deadline) return true;
            }
            if (pieces.size() == start.getPieces().size())
                index = CompletableFuture.supplyAsync(() -> new TrialLayout(pieces), workers);
            return true;
        }
        if (!index.isDone()) return true;
        if (layout == null) {
            layout = index.join();
            cells = layout.cells.long2ObjectEntrySet().fastIterator();
        }
        if (projection == null) {
            int limit = 4096;
            while (cells.hasNext()) {
                var cell = cells.next();
                var pos = BlockPos.of(cell.getLongKey());
                if (!level.getWorldBorder().isWithinBounds(pos) || !StormBlast.loaded(level, pos)
                        || StormSableBodies.inPlot(level, pos)) return false;
                var state = level.getBlockState(pos);
                if (cell.getValue().matches(state)) {
                    if (state.hasBlockEntity() && level.getBlockEntity(pos) == null) return false;
                    layout.accept(pos, cell.getValue());
                } else {
                    // Features such as monster rooms can replace part of the vanilla shell.
                    // Never claim the replacement as cargo.
                    cells.remove();
                }
                if (--limit <= 0 || (limit & 63) == 0 && System.nanoTime() >= deadline) return true;
            }
            if (!absorbed.isEmpty()) restoreAbsorbed();
            if (!layout.complete()) return reject("incomplete chamber at " + start.getChunkPos());
            projection = CompletableFuture.supplyAsync(() -> {
                // Keep subsequent plot allocation, light updates and chunk broadcasts local.
                layout.cargo.sort(Comparator.comparingLong((BlockPos p) -> ChunkPos.asLong(p.getX() >> 4, p.getZ() >> 4))
                        .thenComparingInt(BlockPos::getY));
                return new TrialChamberGeometry(layout.cargo);
            }, workers);
            return true;
        }
        if (projection.isDone()) {
            quarry = projection.join();
            rim = quarry.top + 1;
            for (var c : quarry.columns.values()) {
                if (c.x < minX) minX = c.x;
                if (c.x > maxX) maxX = c.x;
                if (c.z < minZ) minZ = c.z;
                if (c.z > maxZ) maxZ = c.z;
            }
            seating = CompletableFuture.supplyAsync(() -> quarry.exterior(layout.bricks), workers);
        }
        return true;
    }

    private boolean scan(long deadline) {
        var p = new BlockPos.MutableBlockPos();
        var server = level.getServer();
        int radius = server.isDedicatedServer() && level.dimension() == net.minecraft.world.level.Level.OVERWORLD
                && !server.getPlayerList().getOps().isEmpty() ? server.getSpawnProtectionRadius() : 0;
        var spawn = radius > 0 ? level.getSharedSpawnPos() : null;
        int budget = 12288;
        while (column < quarry.survey.size()) {
            var c = quarry.survey.get(column++);
            if (checking && c.optional) continue;
            var chunk = level.getChunkSource().getChunkNow(c.x >> 4, c.z >> 4);
            if (chunk == null || !level.getWorldBorder().isWithinBounds(p.set(c.x, c.floor, c.z))
                    || protectedSpawn(c.x, c.z, spawn, radius)) {
                if (c.optional) continue;
                failed = true;
                return false;
            }
            int high = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, c.x & 15, c.z & 15);
            rim = Math.max(rim, high + 1);
            for (int y = c.floor; y <= high; y++) {
                p.set(c.x, y, c.z);
                if (quarry.cargo.contains(p.asLong())) continue;
                var state = chunk.getBlockState(p);
                if (obstacle(p, state)) quarry.set(p, true);
            }
            budget -= Math.max(1, high - c.floor + 1);
            if (budget <= 0 || System.nanoTime() >= deadline) return false;
        }
        return true;
    }

    static boolean protectedSpawn(int x, int z, BlockPos spawn, int radius) {
        return spawn != null && radius > 0 && Math.max(Math.abs(x - spawn.getX()), Math.abs(z - spawn.getZ())) <= radius;
    }

    private boolean obstacle(BlockPos pos, BlockState state) {
        return !state.isAir() && !state.liquid() && !state.getCollisionShape(level, pos).isEmpty();
    }

    public boolean protects(BlockPos pos) {
        if (closed || start == null) return false;
        return layout != null ? layout.cells.containsKey(pos.asLong())
                : start.getBoundingBox().isInside(pos);
    }

    void pause(long now) {
        if (paused || closed) return;
        paused = true;
        pausedAt = now;
    }

    void resume(long now) {
        if (!paused || suspended) return;
        paused = false;
        progress += Math.max(0, now - pausedAt);
        pausedAt = 0;
    }

    // Keeps the surveyed footprint and blast protection for upper-first checks and
    // resumes from the saved dig pointer; chunks and workers are released.
    void suspend(long now) {
        if (closed || suspended) return;
        suspended = true;
        pause(now);
        if (index != null) index.cancel(false);
        if (projection != null) projection.cancel(false);
        if (seating != null) seating.cancel(false);
        releaseTickets();
    }

    boolean paused() { return paused; }
    boolean suspended() { return suspended; }

    BlockPos reference() {
        if (quarry != null) return quarry.anchor;
        if (start != null) return start.getBoundingBox().getCenter();
        var chunk = new ChunkPos(dig.chunk());
        return new BlockPos(chunk.getMinBlockX() + 8, 64, chunk.getMinBlockZ() + 8);
    }

    int top() { return quarry == null ? Integer.MIN_VALUE : quarry.top; }

    boolean occludesCell(BlockPos pos) {
        if (quarry == null) return false;
        var column = quarry.at(pos);
        return column != null && pos.getY() >= column.floor;
    }

    boolean occludesCylinder(double x, double z, double radius, int minY) {
        if (quarry == null) return false;
        if (maxX < x - radius || minX > x + radius || maxZ < z - radius || minZ > z + radius) return false;
        double r2 = radius * radius;
        for (var column : quarry.columns.values()) {
            if (column.roof < minY) continue;
            double dx = column.x + .5 - x, dz = column.z + .5 - z;
            if (dx * dx + dz * dz <= r2) return true;
        }
        return false;
    }

    boolean intersects(int otherMinX, int otherMaxX, int otherMinZ, int otherMaxZ) {
        return quarry != null && maxX >= otherMinX && minX <= otherMaxX && maxZ >= otherMinZ && minZ <= otherMaxZ;
    }

    public void changed(BlockPos p) {
        if (closed || suspended || layout == null) return;
        var cell = layout.cells.get(p.asLong());
        if (cell != null) {
            if (!moving && !cell.matches(level.getBlockState(p))) failed = true;
            return;
        }
        if (quarry == null || !quarry.swept(p)) return;
        var state = level.getBlockState(p);
        boolean solid = obstacle(p, state);
        if (solid && !quarry.at(p).optional && (moving || ready)) reject("shaft changed at " + p.toShortString());
        quarry.set(p, solid);
        if (solid) rim = Math.max(rim, p.getY() + 1);
    }

    boolean mayBreak(BlockPos pos) {
        return !failed && !closed && !paused && !suspended && !moving && !ready && quarry.swept(pos)
                && level.getWorldBorder().isWithinBounds(pos) && StormBlast.loaded(level, pos)
                && !StormSableBodies.inPlot(level, pos) && !spawnProtected(pos.getX(), pos.getZ())
                && !level.isEmptyBlock(pos);
    }

    private boolean spawnProtected(int x, int z) {
        var server = level.getServer();
        return server.isDedicatedServer() && level.dimension() == net.minecraft.world.level.Level.OVERWORLD
                && !server.getPlayerList().getOps().isEmpty()
                && protectedSpawn(x, z, level.getSharedSpawnPos(), server.getSpawnProtectionRadius());
    }

    private void plan(long deadline) {
        misses.removeIf(m -> m.until <= level.getGameTime());
        if (search == null) {
            var excluded = new ArrayList<BlockPos>();
            for (var miss : misses) excluded.add(miss.point);
            for (var strike : rounds) {
                excluded.add(strike.hit);
                excluded.add(strike.goal);
            }
            search = new SphereStrikePlanner(quarry, excluded, this::outsideHeight, obstructedDrops);
        }
        if (!search.advance(deadline)) return;
        var best = search.best();
        search = null;
        if (best != null && SphereStrikePlanner.worthRound(best.gain(), peak)) target = best;
        else {
            fine = rounds.isEmpty();
            nextPlan = level.getGameTime() + (fine ? 160 : 12);
        }
    }

    private int outsideHeight(int x, int z) {
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return chunk == null ? level.getMaxBuildHeight()
                : chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15);
    }

    static boolean separateDrops(BlockPos first, BlockPos second) {
        double dx = first.getX() - second.getX(), dz = first.getZ() - second.getZ();
        return dx * dx + dz * dz >= 12 * 12;
    }

    Strike next(Vec3 core) {
        if (target == null || closed || failed || ready || paused || suspended || rounds.size() >= MAX_STRIKES) return null;
        var goal = target.block();
        target = null;
        if (!quarry.rock(goal) || !mayBreak(goal)) return null;
        int y = (int) Math.min(level.getMaxBuildHeight() - 7, Math.max(rim + 18, core.y + 24));
        var origin = new BlockPos(goal.getX(), y, goal.getZ());
        var strike = new Strike(origin, goal);
        if (y <= goal.getY() + 6 || !StormSableBodies.space(level, origin) || strike.shot() == null) {
            avoid(goal);
            return null;
        }
        rounds.add(strike);
        nextPlan = level.getGameTime() + 8;
        return strike;
    }

    private void avoid(BlockPos goal) {
        // Keep failed approaches excluded across other successful flights.
        // Do not keep retrying an overhanging lip or a vetoed section.
        misses.add(new Miss(goal, level.getGameTime() + 200));
        search = null;
        target = null;
    }

    final class Strike {
        final BlockPos origin, goal;
        private BlockPos hit;
        private BlastCommit commit;
        private boolean ended;

        Strike(BlockPos origin, BlockPos goal) {
            this.origin = origin;
            this.goal = goal;
            hit = goal;
        }

        boolean valid() { return !closed && !failed && !ready && !fine && !paused && !suspended; }
        boolean done() {
            if (!ended || commit != null && !commit.done()) return false;
            if (commit != null) {
                int useful = 0;
                for (var pos : commit.removed()) {
                    var c = quarry.at(pos);
                    if (c != null && !c.optional && quarry.swept(pos)) useful++;
                    if (SphereStrikePlanner.productive(useful, peak)) break;
                }
                if (!SphereStrikePlanner.productive(useful, peak)) {
                    blockDrop();
                    avoid(goal);
                }
            }
            return true;
        }
        private void blockDrop() {
            obstructedDrops.add(BlockPos.asLong(goal.getX(), 0, goal.getZ()));
        }

        void end() { ended = true; }
        boolean permits(BlockPos p) { return valid() && mayBreak(p); }

        StormGeodeMotion.Shot shot() {
            if (!valid() || !quarry.rock(goal) || !mayBreak(goal)
                    || obstructedDrops.contains(BlockPos.asLong(goal.getX(), 0, goal.getZ()))) return null;
            // The first contact and the intended floor can differ by several
            // storeys. Two 3D exclusion balls alone cannot reserve a drop line.
            for (var other : rounds) {
                if (other != this && !separateDrops(goal, other.goal)) return null;
            }
            var at = Vec3.atCenterOf(origin);
            var aim = Vec3.atBottomCenterOf(goal.above());
            var flight = StormSableBodies.verticalShot(level, at, aim);
            if (flight == null) return null;
            hit = quarry.contact(goal, TrialExcavation.this::outsideHeight);
            if (hit == null || !mayBreak(hit)) return null;
            int gain = new SphereStrikePlanner(quarry, List.of()).estimate(hit);
            if (!SphereStrikePlanner.worthRound(gain, peak)) return null;
            peak = Math.max(peak, gain);
            return flight;
        }

        void submitted(BlastCommit work, boolean accepted, Vec3 landing) {
            if (!contacts.add(BlockPos.containing(landing).asLong()) || landing.y > hit.getY() + 6) blockDrop();
            commit = work;
            if (!accepted) failed = true;
            else if (work == null) avoid(goal);
        }
    }

    private boolean reserved(BlockPos block) {
        if (target != null && target.hit().distSqr(block) < 225) return true;
        for (var flight : rounds) if (flight.hit.distSqr(block) < 225) return true;
        return false;
    }

    private void drill(StormRings rings, int limit) {
        int budget = 512;
        while (budget-- > 0 && drilling.size() < limit) {
            var c = quarry.order.get(drillCursor++ % quarry.order.size());
            if (c.rock.isEmpty()) continue;
            var block = c.top();
            if (!fine && reserved(block)) continue;
            if (!drilling.add(block.asLong())) continue;
            var mouth = new Vec3(c.x + .5, rim + 2, c.z + .5);
            rings.drill(new StormRingDrill(shaftId, block, mouth, 10,
                    () -> !closed && !failed && !moving && !ready && !paused && !suspended,
                    this::mayBreak, result -> {
                        drilling.remove(block.asLong());
                        if (closed || result == null) return;
                        if (!result.accepted()) return;
                        for (var p : result.removed()) quarry.set(p, false);
                    }, null, quarry.cargo));
        }
    }

    private int seatCursor;
    private final List<StormCarryCrew.CarrySeat> seats = new ArrayList<>();
    final List<List<Integer>> routes = new ArrayList<>();

    private boolean verifySeats(long deadline) {
        var candidates = seating.join();
        while (seatCursor < candidates.size() && seats.size() < StormFormationPackets.MAX_SEATS) {
            var candidate = candidates.get(seatCursor++);
            var p = candidate.cell();
            if (level.isEmptyBlock(p) && level.isEmptyBlock(candidate.entry())) {
                var entry = candidate.entry();
                int face = 1; // UP, the direct vertical lane
                if (!entry.equals(p)) {
                    face = net.minecraft.core.Direction.fromDelta(entry.getX()-p.getX(), 0, entry.getZ()-p.getZ()).get3DDataValue();
                    var c = quarry.at(p);
                    c.exit = Math.min(c.exit, p.getY());
                    shaft.changed(c);
                }
                seats.add(new StormCarryCrew.CarrySeat(Vec3.atCenterOf(p.subtract(quarry.anchor)), face));
                routes.add(candidate.route(quarry.anchor, rim + 2));
            }
            if ((seatCursor & 127) == 0 && System.nanoTime() >= deadline) return false;
        }
        return true;
    }

    List<StormCarryCrew.CarrySeat> seats() { return seats; }

    // Trapped rock that no observed physical ring station can reach is kept as
    // part of the chamber and moved with it into the Sable plot instead.
    private boolean absorbTrapped() {
        var terrain = new StormRingNavigation.Terrain(level);
        int budget = ABSORB_BUDGET;
        boolean absorbed = false;
        for (var c : quarry.order) {
            if (c.rock.isEmpty()) continue;
            var bits = (BitSet) c.rock.clone();
            for (int bit = bits.nextSetBit(0); bit >= 0 && budget > 0; bit = bits.nextSetBit(bit + 1)) {
                int y = c.floor + bit;
                if (c.roof <= y) continue;
                budget--;
                var pos = new BlockPos(c.x, y, c.z);
                if (!unreachable(pos, c, terrain)) continue;
                if (absorb(pos, c)) absorbed = true;
            }
        }
        return absorbed;
    }

    private boolean unreachable(BlockPos pos, ExcavationVolume.Column c, StormRingNavigation.Terrain terrain) {
        return unreachable(level, quarry, shaftId, rim, pos, c, this::mayBreak, terrain);
    }

    static boolean unreachable(ServerLevel level, TrialChamberGeometry quarry, int shaftId, int rim,
                               BlockPos pos, ExcavationVolume.Column c, java.util.function.Predicate<BlockPos> mask,
                               StormRingNavigation.Terrain terrain) {
        var probe = new StormRingDrill(shaftId, pos, new Vec3(c.x + .5, rim + 2, c.z + .5), 10,
                () -> true, mask, ignored -> {}, null, quarry.cargo);
        var point = probe.target(level);
        if (point == null) return false;
        for (var station : probe.stations(point)) {
            var stop = station.stop();
            if (!probe.visible(terrain, stop, point)) continue;
            if (!StormRingNavigation.clear(terrain, stop, stop)) continue;
            if (StormRingNavigation.clear(terrain, probe.entry(), stop)) return false;
            if (!canopyAbove(quarry, stop)) return false;
        }
        return true;
    }

    static boolean canopyAbove(TrialChamberGeometry quarry, Vec3 stop) {
        int x = (int) Math.floor(stop.x), z = (int) Math.floor(stop.z);
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            var column = quarry.columns.get(BlockPos.asLong(x + dx, 0, z + dz));
            if (column == null || column.roof <= stop.y) return false;
        }
        return true;
    }

    private boolean absorb(BlockPos pos, ExcavationVolume.Column c) {
        var state = level.getBlockState(pos);
        if (state.isAir() || state.liquid() || state.getCollisionShape(level, pos).isEmpty()) return false;
        long key = pos.asLong();
        if (layout.cells.containsKey(key)) return false;
        quarry.set(pos, false);
        layout.cells.put(key, new TrialLayout.Expected(state.getBlock(), -1));
        layout.cargo.add(pos.immutable());
        quarry.cargo.add(key);
        if (absorbed.add(key)) absorbedDirty = true;
        if (shaft != null) shaft.changed(c);
        return true;
    }

    private void restoreAbsorbed() {
        var valid = new LongOpenHashSet();
        for (long key : absorbed) {
            var pos = BlockPos.of(key);
            if (layout.cells.containsKey(key)) continue;
            if (!level.getWorldBorder().isWithinBounds(pos) || !StormBlast.loaded(level, pos)
                    || StormSableBodies.inPlot(level, pos)) continue;
            var state = level.getBlockState(pos);
            if (state.isAir() || state.liquid() || state.getCollisionShape(level, pos).isEmpty()) continue;
            layout.cells.put(key, new TrialLayout.Expected(state.getBlock(), -1));
            layout.cargo.add(pos.immutable());
            valid.add(key);
        }
        if (valid.size() != absorbed.size()) {
            absorbed.clear();
            absorbed.addAll(valid);
            absorbedDirty = true;
        }
    }

    StormStructureData.Dig digState() {
        return new StormStructureData.Dig(dig.epoch(), dig.chunk(), dig.started(), absorbed.toLongArray());
    }

    boolean absorbedDirty() { return absorbedDirty; }
    void clearAbsorbedDirty() { absorbedDirty = false; }

    String status() {
        if (suspended) return "suspended" + (quarry == null ? "" : " rock=" + quarry.remaining());
        if (quarry == null) return "survey pieces=" + pieces.size() + " chunks=" + verifiedChunks + "/" + needed.size();
        if (!moving && !ready && quarry.remaining() > 0 && quarry.remaining() <= 100) {
            for (var c : quarry.order) if (!c.rock.isEmpty()) {
                return "drill rock=" + quarry.remaining() + " first=" + c.top().toShortString()
                        + " roof=" + c.roof + " drills=" + drilling.size() + " spheres=" + rounds.size();
            }
        }
        String phase = moving ? "assembly" : ready ? "gather" : !surveyed ? "survey"
                : fine ? "drill" : "excavate";
        return phase
                + " cargo=" + quarry.cargo.size() + " columns=" + column + "/" + quarry.survey.size()
                + " rock=" + quarry.remaining() + " spheres=" + rounds.size() + " drills=" + drilling.size();
    }
    void moving() { moving = true; }

    void close() {
        if (closed) return;
        closed = true;
        StormBlast.protect(level, null);
        if (index != null) index.cancel(false);
        if (projection != null) projection.cancel(false);
        if (seating != null) seating.cancel(false);
        releaseTickets();
    }

    private void releaseTickets() {
        for (var pos : held) level.getChunkSource().removeRegionTicket(TICKET, pos, 0, ticket);
        held.clear();
    }
}
