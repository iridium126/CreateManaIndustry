package com.iridium126.createmanaindustry.content.allaystorm;

import at.petrak.hexcasting.api.HexAPI;
import at.petrak.hexcasting.api.misc.DiscoveryHandlers;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.function.IntBinaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.Vec3;

/** Server-owned target and resumable, fixed-height route. */
final class StormChase {
    private static final int CELL = StormTerrainHeight.TILE, HORIZON = 128;
    private static final int SLICE = 64, LIMIT = 2048, REPLAN = 8, RETARGET = 200;
    static final int PLAN_TILES = 768, PROBES = 64;
    static final int OPEN = 0, UNKNOWN = 1, BLOCKED = 2, DEFERRED = 3;
    private static final int[] DX = {1, 0, -1, 0, 1, -1, -1, 1};
    private static final int[] DZ = {0, 1, 0, -1, 1, 1, -1, -1};
    private final ArrayDeque<Vec3> route = new ArrayDeque<>();
    private final Long2IntOpenHashMap tiles = new Long2IntOpenHashMap();
    private UUID target;
    private long nextTarget, nextPlan;
    private Search search;
    private Vec3 routeGoal;
    private boolean directRoute;

    private BlockPos obstacle;
    private int obstruction;
    private final BlockPos.MutableBlockPos witness = new BlockPos.MutableBlockPos();

    private static final int CONFIRM = 24;
    private BlockPos ahead;

    BlockPos mountain() { return obstruction >= CONFIRM ? obstacle : null; }

    static boolean sameArea(BlockPos a, BlockPos b) {
        if (a == null || b == null) return false;
        double dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz <= 12 * 12;
    }

    void evidence(BlockPos contact) {
        if (contact == null) {
            obstruction = 0;
            ahead = null;
        } else obstruction = sameArea(contact, obstacle) ? Math.min(CONFIRM, obstruction + 1) : 1;
        obstacle = contact;
    }

    // The route planner may already be going around the ridge. Sample the original
    // bearing too, but require two neighbouring live tiles before committing stock.
    private static BlockPos ahead(ServerLevel level, Vec3 center, Vec3 goal, float radius) {
        double distance = Math.sqrt(horizontalSquared(center, goal));
        if (distance < 8) return null;
        double dx = (goal.x - center.x) / distance, dz = (goal.z - center.z) / distance;
        double reach = Math.min(distance, radius * 1.15 + 48);
        for (int step = 8; step <= reach; step += 8) {
            int x = Mth.floor(center.x + step * dx) & -CELL;
            int z = Mth.floor(center.z + step * dz) & -CELL;
            var hit = surface(level,x,z,center.y - 8);
            if (hit == null) continue;
            int sideX = Math.abs(dx) >= Math.abs(dz) ? 0 : CELL;
            int sideZ = sideX == 0 ? CELL : 0;
            if (surface(level,x+sideX,z+sideZ,center.y-8) != null
                    || surface(level,x-sideX,z-sideZ,center.y-8) != null) return hit;
        }
        return null;
    }

    static BlockPos refresh(ServerLevel level, BlockPos original, double floor) {
        int x = original.getX() & -CELL, z = original.getZ() & -CELL;
        BlockPos best = null;
        for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) {
            var next = surface(level,x+i*CELL,z+j*CELL,floor);
            if (sameArea(next,original) && (best == null || next.distSqr(original) < best.distSqr(original))) best = next;
        }
        return best;
    }

    void replan() {
        evidence(null);
        tiles.clear();
        route.clear();
        search = null;
        routeGoal = null;
        nextPlan = Long.MIN_VALUE;
    }

    void reset() {
        evidence(null);
        target = null;
        nextTarget = nextPlan = Long.MIN_VALUE;
        route.clear();
        search = null;
        routeGoal = null;
    }

    Vec3 step(ServerLevel level, StormTerrainHeight terrain, Vec3 center, float radius, long now) {
        var player = target == null ? null : level.getPlayerByUUID(target);
        if (now >= nextTarget || target != null && !eligible(player)) {
            var selected = pick(level.players(), target, center);
            UUID id = selected == null ? null : selected.getUUID();
            if (!java.util.Objects.equals(id, target)) {
                evidence(null);
                route.clear();
                search = null;
                routeGoal = null;
            }
            target = id;
            player = selected;
            nextTarget = now + RETARGET;
        }
        if (!eligible(player)) { evidence(null); return center; }
        Vec3 goal = new Vec3(player.getX(), center.y, player.getZ());
        Vec3 next = pursue(center, goal, radius, now, terrain::height, level.getWorldBorder(), level.getMinBuildHeight());
        BlockPos contact = witness.getY() == 0 ? null : surface(level,witness.getX(),witness.getZ(),center.y-8);
        if ((now & 3) == 0) ahead = ahead(level, center, goal, radius);
        evidence(contact != null ? contact : ahead);
        return next;
    }

    // Use exactly the live samples behind the median. A cold estimate cannot authorize a shot.
    private static BlockPos surface(ServerLevel level,int x,int z,double floor) {
        if (!level.getWorldBorder().isWithinBounds(new BlockPos(x,0,z))) return null;
        var chunk = level.getChunkSource().getChunkNow(x>>4,z>>4);
        if (chunk == null) return null;
        BlockPos hit = null;
        int tall = 0;
        for (int i=0;i<3;i++) {
            int sx=x+(i==0 ? 0 : i==1 ? 3 : 2), sz=z+(i==2 ? 3 : 0);
            int y=chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,sx&15,sz&15);
            if (y+1<=floor) continue;
            var pos = new BlockPos(sx,y,sz);
            var state = chunk.getBlockState(pos);
            if (state.isAir() || !state.getFluidState().isEmpty() || state.getDestroySpeed(level,pos)<0
                    || state.getCollisionShape(level,pos).isEmpty()) continue;
            tall++;
            if (hit == null || hit.getY()>y) hit=pos;
        }
        return tall >= 2 ? hit : null;
    }

    Vec3 pursue(Vec3 center, Vec3 goal, float radius, long now, IntBinaryOperator heights,
                WorldBorder border, int minHeight) {
        witness.set(0,0,0);
        if (horizontalSquared(center, goal) < 1) {
            search = null;
            route.clear();
            return center;
        }
        tiles.clear();
        var footprint = new Footprint(heights, tiles, border.getMinX(), border.getMaxX(), border.getMinZ(),
                border.getMaxZ(), minHeight, center.y - 8, radius * 1.15 + 1.5,witness);
        while (!route.isEmpty() && horizontalSquared(center, route.getFirst()) < 1e-8) route.removeFirst();
        if (routeGoal != null && routeGoal.y != center.y) route.clear();
        // Keep a moving player's current plan alive across slices. A new target resets it in step().
        if (search != null && (search.radius < radius || search.start.y != center.y)) search = null;
        if (now >= nextPlan && search == null) {
            nextPlan = now + REPLAN;
            Vec3 look = approach(center, goal, HORIZON);
            // Motion along the same far-away bearing does not invalidate a local route.
            boolean changed = routeGoal == null || horizontalSquared(approach(center, routeGoal, HORIZON), look) >= CELL * CELL;
            if (route.isEmpty() || changed || !directRoute) plan(footprint, center, goal, look, radius, changed);
        }
        if (search != null && search.advance(footprint)) {
            List<Vec3> found = search.route();
            if (!found.isEmpty()) {
                route.clear();
                if (horizontalSquared(center, search.start) >= 1e-8) route.add(search.start);
                route.addAll(found);
                routeGoal = search.goal;
                directRoute = false;
            }
            search = null;
        }
        if (route.isEmpty() && search != null) return center;
        Vec3 waypoint = route.isEmpty() ? goal : route.getFirst();
        Vec3 next = approach(center, waypoint, AllayStormManager.CHASE_SPEED / 20);
        // Only the current tick can authorize a move, even after a cached search or a full planning budget.
        int move = footprint.check(next.x, next.z, true);
        if (move == OPEN) return next;
        if (move == BLOCKED) {
            search = null;
            route.clear();
            routeGoal = null;
        }
        return center;
    }

    private void plan(Clearance clearance, Vec3 center, Vec3 goal, Vec3 look, float radius, boolean changed) {
        int direct = segment(clearance, center, look);
        if (direct == OPEN) {
            route.clear();
            route.add(look);
            routeGoal = goal;
            directRoute = true;
        } else if (direct == BLOCKED && (route.isEmpty() || changed)) {
            // Hand off at a fixed point on the current leg. Don't fly past an in-flight search's origin
            // or jump back to an old center when it completes.
            Vec3 start = center;
            if (!route.isEmpty()) {
                start = approach(center, route.getFirst(), CELL);
                route.clear();
                route.add(start);
            }
            search = new Search(start, goal, approach(start, goal, HORIZON), Mth.ceil(radius));
        }
        // A cold horizon isn't evidence of a mountain. Advance locally if we can.
    }

    /** World-aligned 4-block tiles. At most seven strides per radius, hence <= 15x15 tiles per footprint. */
    private record Footprint(IntBinaryOperator heights, Long2IntOpenHashMap tiles, double minX, double maxX,
                             double minZ, double maxZ, int minY, double floor, double reach, BlockPos.MutableBlockPos witness) implements Clearance {
        @Override public int at(double x, double z) { return check(x, z, false); }

        int check(double x, double z, boolean move) {
            if (x - reach < minX || x + reach > maxX || z - reach < minZ || z + reach > maxZ
                    || floor < minY) return BLOCKED;
            int stride = CELL * Mth.ceil(reach / (7 * CELL));
            int lowX = Math.floorDiv(Mth.floor(x - reach), stride) * stride;
            int lowZ = Math.floorDiv(Mth.floor(z - reach), stride) * stride;
            boolean missing = false;
            for (int sx = lowX; sx < x + reach; sx += stride) {
                double dx = Math.max(0, Math.max(sx - x, x - sx - CELL));
                double remaining = reach * reach - dx * dx;
                for (int sz = lowZ; sz < z + reach; sz += stride) {
                    double dz = Math.max(0, Math.max(sz - z, z - sz - CELL));
                    if (dz * dz > remaining) continue;
                    long key = ChunkPos.asLong(sx, sz);
                    int state = tiles.getOrDefault(key, -1);
                    if (state == -1) {
                        if (!move && tiles.size() >= PLAN_TILES) return DEFERRED;
                        int height = heights.applyAsInt(sx, sz);
                        state = height == StormTerrainHeight.UNKNOWN ? UNKNOWN : height > floor ? BLOCKED : OPEN;
                        tiles.put(key, state);
                    }
                    if (state == BLOCKED) {
                        if (move) witness.set(sx,1,sz);
                        return BLOCKED;
                    }
                    if (state == UNKNOWN) missing = true;
                }
            }
            return missing ? UNKNOWN : OPEN;
        }
    }

    private static boolean eligible(net.minecraft.world.entity.player.Player player) {
        return player != null && player.isAlive() && !player.isCreative() && !player.isSpectator();
    }

    static ServerPlayer pick(List<ServerPlayer> players, UUID current, Vec3 center) {
        ServerPlayer best = null;
        long score = -1;
        double distance = Double.POSITIVE_INFINITY;
        for (ServerPlayer player : players) {
            if (!eligible(player)) continue;
            long media = CreateManaIndustry.HEX_ACTIVE ? media(player) : 0;
            double range = horizontalSquared(center, player.position());
            if (best == null || better(media, player.getUUID(), range, score, best.getUUID(), distance, current)) {
                best = player;
                score = media;
                distance = range;
            }
        }
        return best;
    }

    static boolean better(long a, UUID id, double range, long b, UUID incumbent, double incumbentRange, UUID current) {
        if (a != b) return a > b;
        if (a > 0 && id.equals(current) != incumbent.equals(current)) return id.equals(current);
        int byRange = Double.compare(range, incumbentRange);
        return byRange < 0 || byRange == 0 && id.compareTo(incumbent) < 0;
    }

    private static long media(ServerPlayer player) {
        long total = media(0, player.getInventory().items);
        total = media(total, player.getInventory().armor);
        total = media(total, player.getInventory().offhand);
        return media(total, DiscoveryHandlers.collectExtraEquipments(player));
    }

    private static long media(long total, Iterable<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            var holder = HexAPI.instance().findMediaHolder(stack);
            if (holder == null || !holder.canProvide()) continue;
            long amount = Math.max(0, holder.withdrawMedia(-1, true));
            if (amount >= Long.MAX_VALUE - total) return Long.MAX_VALUE;
            total += amount;
        }
        return total;
    }

    private static Vec3 approach(Vec3 from, Vec3 to, double max) {
        double distance = Math.sqrt(horizontalSquared(from, to));
        return distance <= max ? to : from.lerp(to, max / distance);
    }

    private static double horizontalSquared(Vec3 a, Vec3 b) {
        double dx = a.x - b.x, dz = a.z - b.z;
        return dx * dx + dz * dz;
    }

    private static int segment(Clearance clearance, Vec3 from, Vec3 to) {
        int steps = Math.max(1, Mth.ceil(Math.sqrt(horizontalSquared(from, to)) / CELL));
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            int result = clearance.at(Mth.lerp(t, from.x, to.x), Mth.lerp(t, from.z, to.z));
            if (result != OPEN) return result;
        }
        return OPEN;
    }

    @FunctionalInterface
    interface Clearance {
        int at(double x, double z);
    }

    private record Node(int x, int z, double cost, double estimate, Node parent) {}

    static final class Search {
        final Vec3 start, goal;
        final double finish;
        final Long2IntOpenHashMap checked = new Long2IntOpenHashMap();
        final float radius;
        final Long2DoubleOpenHashMap costs = new Long2DoubleOpenHashMap();
        final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.<Node>comparingDouble(n -> n.cost + n.estimate)
                .thenComparingDouble(Node::estimate).thenComparingInt(Node::x).thenComparingInt(Node::z));
        Node best;
        int expanded;
        private boolean waitedForTerrain;

        Search(Vec3 start, Vec3 goal, Vec3 look, float radius) {
            this.start = start;
            this.goal = goal;
            // A distant goal's 128-block look point can itself lie inside a mountain.
            // Accept equivalent progress around it, not just a path to that exact point.
            finish = Math.sqrt(horizontalSquared(look, goal)) + CELL;
            checked.defaultReturnValue(UNKNOWN);
            this.radius = radius;
            best = new Node(0, 0, 0, estimate(start), null);
            costs.defaultReturnValue(Double.POSITIVE_INFINITY);
            costs.put(0, 0);
            open.add(best);
        }

        Vec3 point(int x, int z) { return start.add(x * CELL, 0, z * CELL); }
        double estimate(Vec3 point) { return Math.sqrt(horizontalSquared(point, goal)); }
        private static long key(int x, int z) { return BlockPos.asLong(x, 0, z); }

        List<Vec3> route() {
            var points = new ArrayDeque<Vec3>();
            for (Node node = best; node.parent != null; node = node.parent) points.addFirst(point(node.x, node.z));
            return List.copyOf(points);
        }

        boolean advance(Clearance clearance) {
            int probes = PROBES;
            for (int pop = 0; pop < SLICE && expanded < LIMIT && !open.isEmpty() && probes >= DX.length; pop++) {
                Node node = open.peek();
                if (node.cost != costs.get(key(node.x, node.z))) {
                    open.remove();
                    continue;
                }
                if (node.estimate < best.estimate) best = node;
                if (node.estimate <= finish) return true;
                // One clearance per grid point, not per incoming edge. Diagonals still need both sides.
                int allowed = 0;
                boolean pending = false;
                for (int i = 0; i < DX.length; i++) {
                    if (i >= 4 && ((allowed & (1 << (i - 4))) == 0
                            || (allowed & (1 << ((i - 3) & 3))) == 0)) continue;
                    int x = node.x + DX[i], z = node.z + DZ[i];
                    if (Math.abs(x) > HORIZON / CELL * 2 || Math.abs(z) > HORIZON / CELL * 2) continue;
                    long key = key(x, z);
                    int state = checked.get(key);
                    if (state == UNKNOWN) {
                        probes--;
                        state = clearance.at(start.x + x * CELL, start.z + z * CELL);
                        if (state == DEFERRED) return false; // Retry this exact node with a fresh tile budget.
                        if (state != UNKNOWN) checked.put(key, state);
                    }
                    if (state == UNKNOWN) pending = true;
                    if (state == OPEN) allowed |= 1 << i;
                }
                // Give a cold batch one tick to arrive. A persistent gap must not starve known alternatives;
                // never cache a missing cell or route through it. Other edges and replans can retry it.
                if (pending && !waitedForTerrain) {
                    waitedForTerrain = true;
                    return false;
                }
                open.remove();
                expanded++;
                for (int i = 0; i < DX.length; i++) {
                    if ((allowed & (1 << i)) == 0) continue;
                    int x = node.x + DX[i], z = node.z + DZ[i];
                    long key = key(x, z);
                    double cost = node.cost + (i < 4 ? CELL : CELL * Math.sqrt(2));
                    if (cost >= costs.get(key)) continue;
                    costs.put(key, cost);
                    open.add(new Node(x, z, cost, estimate(point(x, z)), node));
                }
            }
            return open.isEmpty() || expanded == LIMIT;
        }
    }
}
