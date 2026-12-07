package com.iridium126.createmanaindustry.compat.trickster.partition;

import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager.Domain;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Per-dimension bounds hierarchy, rebuilt only after a field is added or removed. */
final class PartitionIndex {
    private static final int LEAF_SIZE = 4;
    private record Node(AABB bounds, int from, int to, int afterSubtree) {}

    private static final class Fields {
        // The existing ordering also decides which field wins exact ties.
        final ArrayList<Domain> ordered = new ArrayList<>();
        Node[] nodes;

        Node[] nodes() {
            if (nodes == null) {
                var result = new ArrayList<Node>();
                build(result, 0, ordered.size());
                nodes = result.toArray(Node[]::new);
            }
            return nodes;
        }

        private AABB build(ArrayList<Node> result, int from, int to) {
            int index = result.size();
            result.add(null);
            AABB bounds;
            if (to - from <= LEAF_SIZE) {
                bounds = ordered.get(from).barrier().bounds.box();
                for (int i = from + 1; i < to; i++) bounds = bounds.minmax(ordered.get(i).barrier().bounds.box());
                result.set(index, new Node(bounds, from, to, result.size()));
            } else {
                int mid = (from + to) >>> 1;
                bounds = build(result, from, mid).minmax(build(result, mid, to));
                result.set(index, new Node(bounds, from, from, result.size()));
            }
            return bounds;
        }
    }

    private final Map<ServerLevel, Fields> worlds = new IdentityHashMap<>();

    boolean active(Level level) {
        return worlds.containsKey(level);
    }

    private static int nextLeaf(Node[] nodes, AABB query, int i) {
        while (i < nodes.length) {
            var node = nodes[i];
            var b = node.bounds;
            if (query.maxX < b.minX || query.minX > b.maxX || query.maxY < b.minY || query.minY > b.maxY
                    || query.maxZ < b.minZ || query.minZ > b.maxZ) {
                i = node.afterSubtree;
            } else {
                if (node.from != node.to) return i;
                i++;
            }
        }
        return i;
    }

    boolean crosses(Level level, Vec3 from, Vec3 to, UUID ignored) {
        var fields = worlds.get(level);
        if (fields == null) return false;
        var path = new AABB(from, to);
        var nodes = fields.nodes();
        for (int i = nextLeaf(nodes, path, 0); i < nodes.length; i = nextLeaf(nodes, path, i + 1)) {
            var node = nodes[i];
            for (int j = node.from; j < node.to; j++) {
                var domain = fields.ordered.get(j);
                if (!domain.chain().id().equals(ignored)
                        && domain.barrier().bounds.crosses(from.x, from.y, from.z, to.x, to.y, to.z)) return true;
            }
        }
        return false;
    }

    boolean conflict(Level level, PartitionBounds bounds, UUID chain) {
        var fields = worlds.get(level);
        if (fields == null) return false;
        var box = bounds.box();
        var nodes = fields.nodes();
        for (int i = nextLeaf(nodes, box, 0); i < nodes.length; i = nextLeaf(nodes, box, i + 1)) {
            var node = nodes[i];
            for (int j = node.from; j < node.to; j++) {
                var domain = fields.ordered.get(j);
                if (!domain.chain().id().equals(chain) && bounds.conflicts(domain.barrier().bounds)) return true;
            }
        }
        return false;
    }

    PartitionHit firstHit(Level level, Vec3 from, Vec3 to, AABB box, Entity projectile) {
        var fields = worlds.get(level);
        if (fields == null) return null;
        AABB path = box == null ? new AABB(from, to) : box.expandTowards(to.subtract(from));
        PartitionCollision.Barrier closest = null;
        int face = 0;
        double first = Double.POSITIVE_INFINITY;
        var nodes = fields.nodes();
        for (int i = nextLeaf(nodes, path, 0); i < nodes.length; i = nextLeaf(nodes, path, i + 1)) {
            var node = nodes[i];
            for (int j = node.from; j < node.to; j++) {
                var barrier = fields.ordered.get(j).barrier();
                if (!barrier.bounds.overlaps(path)) continue;
                if (projectile != null && PartitionCollision.escaping(barrier, projectile, box)) continue;
                double contact = box == null ? barrier.bounds.rayContact(from, to) : barrier.bounds.sweepContact(box, from, to);
                if (!Double.isFinite(contact)) continue;
                int side = (int) contact / 2;
                double time = contact - side * 2;
                if (time < first) {
                    first = time;
                    face = side;
                    closest = barrier;
                }
            }
        }
        return closest == null ? null : PartitionHit.at(closest, from, to, first, face);
    }

    void add(Domain domain) {
        var fields = worlds.computeIfAbsent(domain.level(), ignored -> new Fields());
        var ordered = fields.ordered;
        int x = domain.barrier().bounds.minX();
        int i = ordered.size();
        while (i > 0 && ordered.get(i - 1).barrier().bounds.minX() > x) i--;
        ordered.add(i, domain);
        fields.nodes = null;
    }

    void remove(Domain domain) {
        var fields = worlds.get(domain.level());
        if (fields == null) return;
        fields.ordered.remove(domain);
        fields.nodes = null;
        if (fields.ordered.isEmpty()) worlds.remove(domain.level());
    }

    void clear(MinecraftServer server) {
        worlds.keySet().removeIf(level -> {
            if (level.getServer() != server) return false;
            PartitionCollision.clear(level);
            return true;
        });
    }
}
