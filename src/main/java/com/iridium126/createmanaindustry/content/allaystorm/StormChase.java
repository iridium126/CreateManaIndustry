package com.iridium126.createmanaindustry.content.allaystorm;

import at.petrak.hexcasting.api.HexAPI;
import at.petrak.hexcasting.api.misc.DiscoveryHandlers;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/** Server-owned target and resumable, fixed-height route. */
final class StormChase {
    private static final int CELL = StormTerrainHeight.TILE, HORIZON = 128;
    private static final int SLICE = 128, LIMIT = 2048, REPLAN = 8, RETARGET = 200;
    static final int OPEN = 0, UNKNOWN = 1, BLOCKED = 2;
    private static final int[] DX = {1, 0, -1, 0, 1, -1, -1, 1};
    private static final int[] DZ = {0, 1, 0, -1, 1, 1, -1, -1};
    private final ArrayDeque<Vec3> route = new ArrayDeque<>();
    private UUID target;
    private long nextTarget, nextPlan;
    private Search search;
    private Vec3 routeGoal;

    void reset() {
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
                route.clear();
                search = null;
                routeGoal = null;
            }
            target = id;
            player = selected;
            nextTarget = now + RETARGET;
        }
        if (!eligible(player)) return center;
        Vec3 goal = new Vec3(player.getX(), center.y, player.getZ());
        if (horizontalSquared(center, goal) < 1) {
            search = null;
            route.clear();
            return center;
        }
        double reach = radius * 1.15 + 1.5;
        double floor = center.y - 8;
        var bounds = level.getWorldBorder();
        int minHeight = level.getMinBuildHeight();
        Clearance clearance = (x, z) -> {
            if (x - reach < bounds.getMinX() || x + reach > bounds.getMaxX()
                    || z - reach < bounds.getMinZ() || z + reach > bounds.getMaxZ() || floor < minHeight) return BLOCKED;
            int lowX = Math.floorDiv(Mth.floor(x - reach), CELL) * CELL;
            int lowZ = Math.floorDiv(Mth.floor(z - reach), CELL) * CELL;
            boolean missing = false;
            for (int sx = lowX; sx < x + reach; sx += CELL) for (int sz = lowZ; sz < z + reach; sz += CELL) {
                double dx = Math.max(0, Math.max(sx - x, x - sx - CELL));
                double dz = Math.max(0, Math.max(sz - z, z - sz - CELL));
                if (dx * dx + dz * dz > reach * reach) continue;
                int height = terrain.height(sx, sz);
                if (height == StormTerrainHeight.UNKNOWN) missing = true;
                else if (height > floor) return BLOCKED;
            }
            return missing ? UNKNOWN : OPEN;
        };
        if (now >= nextPlan && (search == null || horizontalSquared(search.goal, goal) >= CELL * CELL)) {
            nextPlan = now + REPLAN;
            Vec3 look = approach(center, goal, HORIZON);
            int direct = segment(clearance, center, look, CELL);
            if (direct == OPEN) {
                search = null;
                route.clear();
                route.add(look);
                routeGoal = goal;
            } else if (route.isEmpty() || routeGoal == null || horizontalSquared(routeGoal, goal) >= CELL * CELL) {
                search = new Search(center, goal, look, Mth.ceil(radius));
            }
        }
        if (search != null) {
            if (search.radius < radius || search.start.y != center.y) {
                search = null;
            } else if (search.advance(clearance)) {
                List<Vec3> found = search.route();
                if (!found.isEmpty()) {
                    route.clear();
                    route.addAll(found);
                    routeGoal = search.goal;
                }
                search = null;
            }
        }
        while (!route.isEmpty() && horizontalSquared(center, route.getFirst()) < 1e-8) route.removeFirst();
        if (route.isEmpty() && search != null) return center;
        Vec3 waypoint = route.isEmpty() ? goal : route.getFirst();
        Vec3 next = approach(center, waypoint, AllayStormManager.CHASE_SPEED / 20);
        if (segment(clearance, center, next) == OPEN) return next;
        route.clear();
        routeGoal = null;
        return center;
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
        return segment(clearance, from, to, 1);
    }

    /** Strided sweep: every caller only accepts OPEN, so the first non-OPEN sample is final. */
    private static int segment(Clearance clearance, Vec3 from, Vec3 to, double stride) {
        int steps = Math.max(1, Mth.ceil(Math.sqrt(horizontalSquared(from, to)) / stride));
        int result = OPEN;
        for (int i = 1; i <= steps; i++) {
            Vec3 point = from.lerp(to, i / (double) steps);
            result = Math.max(result, clearance.at(point.x, point.z));
            if (result != OPEN) return result;
        }
        return result;
    }

    @FunctionalInterface
    interface Clearance {
        int at(double x, double z);
    }

    private record Node(int x, int z, double cost, double estimate, Node parent) {}

    static final class Search {
        final Vec3 start, goal, look;
        final float radius;
        final Long2DoubleOpenHashMap costs = new Long2DoubleOpenHashMap();
        final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.<Node>comparingDouble(n -> n.cost + n.estimate)
                .thenComparingDouble(Node::estimate).thenComparingInt(Node::x).thenComparingInt(Node::z));
        Node best;
        int expanded;

        Search(Vec3 start, Vec3 goal, Vec3 look, float radius) {
            this.start = start;
            this.goal = goal;
            this.look = look;
            this.radius = radius;
            best = new Node(0, 0, 0, estimate(start), null);
            costs.defaultReturnValue(Double.POSITIVE_INFINITY);
            costs.put(0, 0);
            open.add(best);
        }

        Vec3 point(int x, int z) { return start.add(x * CELL, 0, z * CELL); }
        double estimate(Vec3 point) { return Math.sqrt(horizontalSquared(point, look)); }
        private static long key(int x, int z) { return BlockPos.asLong(x, 0, z); }

        List<Vec3> route() {
            var points = new ArrayDeque<Vec3>();
            for (Node node = best; node.parent != null; node = node.parent) points.addFirst(point(node.x, node.z));
            return List.copyOf(points);
        }

        boolean advance(Clearance clearance) {
            int stop = Math.min(LIMIT, expanded + SLICE);
            while (!open.isEmpty() && expanded < stop) {
                Node node = open.remove();
                if (node.cost != costs.get(key(node.x, node.z))) continue;
                expanded++;
                Vec3 from = point(node.x, node.z);
                if (node.estimate < best.estimate) best = node;
                if (node.estimate <= CELL && segment(clearance, from, look) == OPEN) return true;
                int allowed = 0;
                for (int i = 0; i < DX.length; i++) {
                    if (i >= 4 && ((allowed & (1 << (i - 4))) == 0
                            || (allowed & (1 << ((i - 3) & 3))) == 0)) continue;
                    int x = node.x + DX[i], z = node.z + DZ[i];
                    if (Math.abs(x) > HORIZON / CELL * 2 || Math.abs(z) > HORIZON / CELL * 2) continue;
                    Vec3 to = point(x, z);
                    if (segment(clearance, from, to) != OPEN) continue;
                    if (i < 4) allowed |= 1 << i;
                    long key = key(x, z);
                    double cost = node.cost + (i < 4 ? CELL : CELL * Math.sqrt(2));
                    if (cost >= costs.get(key)) continue;
                    costs.put(key, cost);
                    open.add(new Node(x, z, cost, estimate(to), node));
                }
            }
            return open.isEmpty() || expanded == LIMIT;
        }
    }
}
