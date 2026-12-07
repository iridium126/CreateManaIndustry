package com.iridium126.createmanaindustry.compat.trickster.partition;

import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.server.level.ServerLevel;
import java.util.*;

/** Common geometry for authoritative server movement and client prediction; no optional mod linkage. */
public final class PartitionCollision {
    public static final class Barrier {
        public final UUID id;
        public final PartitionBounds bounds;
        private final Set<UUID> escaping = new HashSet<>();
        private boolean escapingChanged;

        public Barrier(UUID id, PartitionBounds bounds, Collection<UUID> escaping) {
            this.id = id;
            this.bounds = bounds;
            this.escaping.addAll(escaping);
        }

        public void updateEscaping(Collection<UUID> ids, boolean append) {
            if (!append) escaping.clear();
            escaping.addAll(ids);
        }

        void addEscaping(UUID id) {
            escapingChanged |= escaping.add(id);
        }

        void removeEscaping(UUID id) {
            escapingChanged |= escaping.remove(id);
        }

        void pruneEscaping(ServerLevel level) {
            if (escaping.isEmpty()) return;
            escapingChanged |= escaping.removeIf(id -> {
                var entity = level.getEntity(id);
                return entity == null || !straddles(bounds, groupBox(entity));
            });
        }

        boolean takeEscapingChange() {
            boolean changed = escapingChanged;
            escapingChanged = false;
            return changed;
        }

        List<UUID> escapingSnapshot() {
            return List.copyOf(escaping);
        }
    }
    private static final class Fields {
        final Map<UUID, Barrier> byId = new LinkedHashMap<>();
        List<PartitionBounds> stormBounds;
    }

    private static final Map<Level, Fields> LEVELS = new WeakHashMap<>();
    private static final ThreadLocal<Boolean> TRANSITING=ThreadLocal.withInitial(()->false);
    public interface Transit extends AutoCloseable { void close(); }
    public static boolean transiting(){return TRANSITING.get();}
    public static Transit transit(){boolean previous=TRANSITING.get();TRANSITING.set(true);return ()->{if(previous)TRANSITING.set(true);else TRANSITING.remove();};}
    private PartitionCollision(){}
    public static Collection<Barrier> barriers(Level level) {
        var fields = LEVELS.get(level);
        return fields == null ? List.of() : fields.byId.values();
    }

    public static Barrier barrier(Level level, UUID id) {
        var fields = LEVELS.get(level);
        return fields == null ? null : fields.byId.get(id);
    }

    public static boolean hasBarrier(Level level, UUID id) {
        return barrier(level, id) != null;
    }

    static PartitionHit firstHit(Level level, Vec3 from, Vec3 to) {
        var barriers = barriers(level);
        if (barriers.isEmpty()) return null;
        var path = new AABB(from, to);
        Barrier closest = null;
        int face = 0;
        double first = Double.POSITIVE_INFINITY;
        for (var barrier : barriers) {
            if (!barrier.bounds.overlaps(path)) continue;
            double contact = barrier.bounds.rayContact(from, to);
            if (!Double.isFinite(contact)) continue;
            int side = (int) contact / 2;
            double time = contact - side * 2;
            if (time < first) {
                first = time;
                face = side;
                closest = barrier;
            }
        }
        return closest == null ? null : PartitionHit.at(closest, from, to, first, face);
    }

    public static void put(Level level, Barrier barrier) {
        var fields = LEVELS.computeIfAbsent(level, ignored -> new Fields());
        var previous = fields.byId.put(barrier.id, barrier);
        if (previous == null || !previous.bounds.equals(barrier.bounds)) fields.stormBounds = null;
    }

    public static void remove(Level level, UUID id) {
        var fields = LEVELS.get(level);
        if (fields == null || fields.byId.remove(id) == null) return;
        if (fields.byId.isEmpty()) LEVELS.remove(level);
        else fields.stormBounds = null;
    }

    public static void clear(Level level) { LEVELS.remove(level); }

    public static List<PartitionBounds> stormBounds(Level level) {
        var fields = LEVELS.get(level);
        if (fields == null || ServerConfig.partitionMovementExemptEntities.contains("minecraft:allay")) return List.of();
        if (fields.stormBounds == null)
            fields.stormBounds = fields.byId.values().stream().map(barrier -> barrier.bounds).toList();
        return fields.stormBounds;
    }

    public static void joined(Entity entity) {
        var fields = barriers(entity.level());
        if (fields.isEmpty()) return;
        AABB group = groupBox(entity);
        for (var barrier : fields) if (straddles(barrier.bounds, group)) barrier.addEscaping(entity.getUUID());
    }
    public static boolean exempt(Entity e) {
        if(e.noPhysics||e instanceof Player p&&p.isSpectator())return true;
        Entity vehicle=e.getRootVehicle();
        return ServerConfig.partitionMovementExemptEntities.contains(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString())
                ||ServerConfig.partitionMovementExemptEntities.contains(BuiltInRegistries.ENTITY_TYPE.getKey(vehicle.getType()).toString());
    }
    public static AABB groupBox(Entity entity) {
        Entity root=entity.getRootVehicle();AABB box=root.getBoundingBox();
        for(Entity passenger:root.getIndirectPassengers())box=box.minmax(passenger.getBoundingBox());
        return box;
    }
    private static double[] lo(AABB box){return new double[]{box.minX,box.minY,box.minZ};}
    private static double[] hi(AABB box){return new double[]{box.maxX,box.maxY,box.maxZ};}
    public static boolean straddles(PartitionBounds b,AABB box){return b.straddles(lo(box),hi(box));}
    static boolean escaping(Barrier b,Entity entity,AABB box) {
        UUID id=entity.getRootVehicle().getUUID();
        boolean was=b.escaping.contains(id)||b.escaping.contains(entity.getUUID());
        if(was&&!straddles(b.bounds,box)){b.removeEscaping(id);b.removeEscaping(entity.getUUID());return false;}
        return was;
    }
    public static Vec3 clip(Entity entity,Vec3 move,AABB box) {
        if (entity == null) return move;
        var fields = barriers(entity.level());
        if (fields.isEmpty() || exempt(entity)) return move;
        AABB group = groupBox(entity);
        // Vanilla's step-up probes pass shifted boxes; preserve their offset.
        AABB body = entity.getBoundingBox();
        AABB shifted = group.move(box.minX - body.minX, box.minY - body.minY, box.minZ - body.minZ);
        AABB path = shifted.expandTowards(move).inflate(1e-7);
        ArrayList<Barrier> active = null;
        for (var barrier : fields) {
            if (escaping(barrier, entity, group) || !barrier.bounds.overlaps(path)) continue;
            if (active == null) active = new ArrayList<>();
            active.add(barrier);
        }
        if (active == null) return move;
        double[] low=lo(shifted),high=hi(shifted),delta={move.x,move.y,move.z},result=new double[3];
        // Contact first, then slide in the remaining axes. At most three independent normals can block.
        for(int step=0;step<3;step++) {
            double time=1;int normal=-1;
            for(var b:active)for(int axis=0;axis<3;axis++){double t=b.bounds.contact(axis,delta,low,high);if(t<=time){time=t;normal=axis;}}
            for(int axis=0;axis<3;axis++){double travel=delta[axis]*time;result[axis]+=travel;low[axis]+=travel;high[axis]+=travel;delta[axis]*=1-time;}
            if(normal<0)break;delta[normal]=0;
        }
        return new Vec3(result[0],result[1],result[2]);
    }
    public static boolean teleportAllowed(Entity e,Vec3 destination) {
        if(exempt(e))return true;
        Vec3 from=e.position();AABB box=groupBox(e);
        for(var b:barriers(e.level()))if(!escaping(b,e,box)&&b.bounds.crosses(from.x,from.y,from.z,destination.x,destination.y,destination.z))return false;
        return true;
    }
}
