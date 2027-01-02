package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.physics.config.dimension_physics.DimensionPhysicsData;
import dev.ryanhcode.sable.platform.SableEventPlatform;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Unit;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/** This linkage boundary is only used when Sable is installed. */
public final class StormSableBodies {
    private static final String KEY = "createmanaindustry:storm_geode";
    private static final Map<ServerLevel, Map<UUID, Body>> BY_LEVEL = new IdentityHashMap<>();
    private static boolean initialized;

    private StormSableBodies() {}

    public static void installIfPresent() {
        if (CreateManaIndustry.SABLE_ACTIVE) install();
    }

    private static void install() {
        if (initialized) return;
        Tickets.TYPE.name();
        SableEventPlatform.INSTANCE.onPhysicsTick(StormSableBodies::physics);
        initialized = true;
    }

    static boolean ready(ServerLevel level) {
        install();
        return SubLevelContainer.getContainer(level) != null
                && SubLevelContainer.getContainer(level).physicsSystem().getPipeline()
                    .getClass().getName().endsWith(".RapierPhysicsPipeline");
    }

    static boolean inPlot(ServerLevel level, BlockPos pos) {
        var container = SubLevelContainer.getContainer(level);
        return container != null && container.inBounds(pos);
    }

    static boolean space(ServerLevel level, BlockPos anchor) {
        var container = SubLevelContainer.getContainer(level);
        if (container == null || container.getOccupancy().nextClearBit(0) >= (1 << (2*container.getLogSideLength())))
            return false;
        var box = new AABB(anchor).inflate(5);
        for (var sub : container.getAllSubLevels()) {
            var b = sub.boundingBox();
            if (box.intersects(b.minX(),b.minY(),b.minZ(),b.maxX(),b.maxY(),b.maxZ())) return false;
        }
        for (var offset : StormSphere.CELLS) if (!air(level,anchor.offset(offset))) return false;
        for (var seat : StormSphere.SEATS) if (!air(level,anchor.offset(BlockPos.containing(seat.local())))) return false;
        return true;
    }

    private static boolean air(ServerLevel level, BlockPos p) {
        return !level.isOutsideBuildHeight(p) && level.getWorldBorder().isWithinBounds(p)
                && level.hasChunkAt(p) && level.getBlockState(p).isAir();
    }

    static StormGeodeMotion.Shot trajectory(ServerLevel level, Vec3 at, Vec3 feet) {
        return trajectory(level,at,feet,null);
    }

    static double mass(ServerLevel level, BlockPos p, net.minecraft.world.level.block.state.BlockState state) {
        return dev.ryanhcode.sable.physics.config.block_properties.PhysicsBlockPropertyHelper.getMass(level, p, state);
    }

    static StormGeodeMotion.Shot verticalShot(ServerLevel level, Vec3 at, Vec3 feet) {
        var physics = SubLevelContainer.getContainer(level).physicsSystem();
        var gravity = vec(DimensionPhysicsData.getGravity(level));
        double drag = DimensionPhysicsData.getUniversalDrag(level);
        double dt = .05 / physics.getConfig().substepsPerTick;
        for (int i = 0; i < 11; i++) {
            var shot = StormGeodeMotion.solve(at, feet.add(0, 4.5, 0), gravity, drag, dt, 2 + .75 * i, 72);
            if (shot != null) return shot;
        }
        return null;
    }

    static StormGeodeMotion.Shot trajectory(ServerLevel level, Vec3 at, Vec3 feet, Vec3 mountainCore) {
        var physics = SubLevelContainer.getContainer(level).physicsSystem();
        var bounds = new AABB(BlockPos.containing(at)).inflate(4);
        var terrain = new StormBallistics(level,at,bounds,feet,15);
        if (mountainCore != null) return terrain.carve(mountainCore, vec(DimensionPhysicsData.getGravity(level)),
                DimensionPhysicsData.getUniversalDrag(level), .05/physics.getConfig().substepsPerTick);
        return StormBallistics.select(at,feet.add(0,4.75,0),feet,vec(DimensionPhysicsData.getGravity(level)),
                DimensionPhysicsData.getUniversalDrag(level),.05/physics.getConfig().substepsPerTick,terrain::firstContact);
    }

    static Body sphere(ServerLevel level, Vec3 at) {
        var container = SubLevelContainer.getContainer(level);
        var pose = new dev.ryanhcode.sable.companion.math.Pose3d();
        pose.position().set(at.x,at.y,at.z);
        var sub = (ServerSubLevel)container.allocateNewSubLevel(pose);
        var body = wrap(level,sub);
        try {
            var plot = sub.getPlot();
            plot.newEmptyChunk(plot.getCenterChunk());
            var embedded = plot.getEmbeddedLevelAccessor();
            var block = net.minecraft.world.level.block.Blocks.AMETHYST_BLOCK;
            for (var p : StormSphere.CELLS)
                if (!embedded.setBlock(p,block.defaultBlockState(),3) || !level.getBlockState(body.plotAnchor().offset(p)).is(block))
                    throw new IllegalStateException("Sphere placement rejected");
            var mass = sub.getMassTracker();
            if (mass.getCenterOfMass() == null || !(mass.getMass()>0) || body.blocks().size()!=StormSphere.CELLS.size())
                throw new IllegalStateException("Incomplete sphere");
            sub.logicalPose().position().set(at.x,at.y,at.z);
            container.physicsSystem().getPipeline().teleport(sub,sub.logicalPose().position(),sub.logicalPose().orientation());
            sub.updateLastPose();
            body.retain(true);
            return body;
        } catch (RuntimeException failure) {
            body.remove();
            throw failure;
        }
    }

    static Body assemble(ServerLevel level, BlockPos anchor, java.util.List<BlockPos> blocks) {
        var min = new BlockPos.MutableBlockPos(anchor.getX(), anchor.getY(), anchor.getZ());
        var max = new BlockPos.MutableBlockPos(anchor.getX(), anchor.getY(), anchor.getZ());
        for (BlockPos pos : blocks) {
            min.set(Math.min(min.getX(), pos.getX()), Math.min(min.getY(), pos.getY()), Math.min(min.getZ(), pos.getZ()));
            max.set(Math.max(max.getX(), pos.getX()), Math.max(max.getY(), pos.getY()), Math.max(max.getZ(), pos.getZ()));
        }
        var bounds = new BoundingBox3i(min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ());
        var sub = SubLevelAssemblyHelper.assembleBlocks(level, anchor, blocks, bounds);
        return wrap(level, sub);
    }

    static Body find(ServerLevel level, UUID id) {
        var container = SubLevelContainer.getContainer(level);
        if (container == null || !(container.getSubLevel(id) instanceof ServerSubLevel sub) || sub.isRemoved()) return null;
        return wrap(level, sub);
    }

    static void reconcile(ServerLevel level, StormStructureData saved) {
        var container = SubLevelContainer.getContainer(level);
        if (container == null) return;
        for (ServerSubLevel sub : container.getAllSubLevels()) {
            CompoundTag tag = sub.getUserDataTag();
            if (!sub.isRemoved() && tag != null && tag.contains(KEY) && tag.getCompound(KEY).contains("Origin")) {
                saved.add(sub.getUniqueId(), level.dimension().location(), BlockPos.of(tag.getCompound(KEY).getLong("Origin")));
            }
        }
    }

    static Body wrap(ServerLevel level, ServerSubLevel sub) {
        return BY_LEVEL.computeIfAbsent(level, unused -> new HashMap<>())
                .computeIfAbsent(sub.getUniqueId(), unused -> new Body(level, sub));
    }

    private static void physics(SubLevelPhysicsSystem system, double dt) {
        var bodies = BY_LEVEL.get(system.getLevel());
        if (bodies == null) return;
        for (Body body : bodies.values()) {
            if (!body.sub.isRemoved() && body.control != null) body.control.accept(new Step(body, system, dt));
        }
    }

    // Sable loads persistent tickets even if attacks were disabled between saves.
    static void cancelDisabledFlights(ServerLevel level) {
        var container = SubLevelContainer.getContainer(level);
        if (container == null || container.getAllTickets().isEmpty()) return;
        // Removal mutates the ticket map. Only visit our own tickets, including
        // ones whose user data was lost, and leave other mods' tickets alone.
        var tickets = container.getAllTickets();
        for (UUID id : List.copyOf(tickets.keySet())) {
            if (tickets.get(id).tickets().stream().noneMatch(ticket -> ticket.type() == Tickets.TYPE)) continue;
            if (!(container.getSubLevel(id) instanceof ServerSubLevel sub) || sub.isRemoved()) continue;
            var root = sub.getUserDataTag();
            if (root != null && root.contains(KEY)) {
                var tag = root.getCompound(KEY);
                if (tag.contains(TrialAssembly.MOVING)) continue;
                tag.remove(StormBodyFlight.KEY);
                tag.remove("FlightUntil");
            }
            container.removeForceLoadTicket(sub, Tickets.TYPE, Unit.INSTANCE);
        }
    }

    static void stop(net.minecraft.server.MinecraftServer server) {
        BY_LEVEL.keySet().removeIf(level -> level.getServer() == server);
    }

    static void unload(ServerLevel level) {
        BY_LEVEL.remove(level);
    }

    public static void removed(ServerLevel level, ServerSubLevel sub, SubLevelRemovalReason reason) {
        var bodies = BY_LEVEL.get(level);
        if (bodies != null) bodies.remove(sub.getUniqueId());
        if (reason == SubLevelRemovalReason.REMOVED && sub.getUserDataTag() != null
                && sub.getUserDataTag().contains(KEY)) {
            SubLevelContainer.getContainer(level).removeForceLoadTicket(sub, Tickets.TYPE, Unit.INSTANCE);
            StormStructureData.get(level.getServer()).remove(sub.getUniqueId());
        }
    }

    public static void observeContacts(ServerSubLevel sub, double x, double y, double z) {
        var bodies = BY_LEVEL.get(sub.getLevel());
        if (bodies == null) return;
        Body body = bodies.get(sub.getUniqueId());
        if (body == null) return;
        body.grounded = true;
        if (!body.armed || body.impact != null) return;
        var pose = sub.logicalPose();
        var point = pose.orientation().transform(new Vector3d(x, y, z)).add(pose.position());
        body.impact = vec(point);
        body.control = null;
    }

    public static boolean chamber(ServerSubLevel sub) {
        var tag = sub.getUserDataTag();
        return tag != null && tag.contains(KEY)
                && tag.getCompound(KEY).getInt("Round") == StormBodyFlight.Round.CHAMBER.ordinal();
    }

    public static void restoreTerrainFilter(ServerSubLevel sub) {
        var bodies = BY_LEVEL.get(sub.getLevel());
        var body = bodies == null ? null : bodies.get(sub.getUniqueId());
        if (body != null && body.sub == sub && body.ignoresStaticTerrain())
            body.ignoringStaticTerrain = TerrainCollision.set(sub, true);
    }

    static Vec3 vec(Vector3dc v) {
        return new Vec3(v.x(), v.y(), v.z());
    }

    static final class Body {
        final ServerLevel level;
        private final ServerSubLevel sub;
        Consumer<Step> control;
        Vec3 impact;
        boolean grounded;
        boolean armed;
        boolean assembling;
        private boolean ignoringStaticTerrain;

        Body(ServerLevel level, ServerSubLevel sub) {
            this.level = level;
            this.sub = sub;
        }

        // Rapier installs the mass properties during the first native step.
        void launchWhenReady(Vec3 velocity, Runnable fired) {
            control = new Consumer<>() {
                int steps;
                public void accept(Step step) {
                    if (++steps <= 2) return;
                    step.impulse(velocity.subtract(Body.this.velocity()));
                    control = null;
                    armed = true;
                    fired.run();
                }
            };
        }

        UUID id() { return sub.getUniqueId(); }
        ServerSubLevel subLevel() { return sub; }
        org.joml.Quaterniondc orientation() { return sub.logicalPose().orientation(); }
        boolean removed() { return sub.isRemoved(); }
        Vec3 position() { return vec(sub.logicalPose().position()); }
        Vec3 scale() { return vec(sub.logicalPose().scale()); }
        Vec3 angularVelocity() {
            var system = SubLevelContainer.getContainer(level).physicsSystem();
            return vec(system.getPhysicsHandle(sub).getAngularVelocity(new Vector3d()));
        }
        Vec3 rotationPoint() { return vec(sub.logicalPose().rotationPoint()); }
        BlockPos plotAnchor() { return sub.getPlot().getCenterBlock(); }
        boolean owns(BlockPos pos) { return sub.getPlot().contains(new net.minecraft.world.level.ChunkPos(pos)); }

        List<BlockPos> blocks() { return blocks(false); }
        GeodeEjecta.Measure measure() {
            var b = sub.getPlot().getBoundingBox();
            return new GeodeEjecta.Measure(b.minX(), b.minY(), b.minZ(), b.maxX() - b.minX() + 1,
                    b.maxY() - b.minY() + 1, b.maxZ() - b.minZ() + 1);
        }
        List<BlockPos> blocks(boolean includeLiquids) { return blocks(includeLiquids, null); }
        List<BlockPos> blocks(boolean includeLiquids, GeodeEjecta.Measure measure) {
            var blocks = new ArrayList<BlockPos>();
            for (var holder : sub.getPlot().getLoadedChunks()) {
                var chunk = holder.getChunk();
                var sections = chunk.getSections();
                int x0 = chunk.getPos().getMinBlockX(), z0 = chunk.getPos().getMinBlockZ();
                for (int index = 0; index < sections.length; index++) {
                    var section = sections[index];
                    if (section.hasOnlyAir()) continue;
                    int y0 = chunk.getSectionYFromSectionIndex(index) << 4;
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                        var state = section.getBlockState(x, y, z);
                        if (state.isAir() || !includeLiquids && state.liquid()) continue;
                        var cell = new BlockPos(x0 + x, y0 + y, z0 + z);
                        blocks.add(cell);
                        if (measure != null && !state.liquid()) measure.include(cell);
                    }
                }
            }
            return blocks;
        }
        Vec3 velocity() {
            var system = SubLevelContainer.getContainer(level).physicsSystem();
            return vec(system.getPhysicsHandle(sub).getLinearVelocity(new Vector3d()));
        }
        float localBearing(Vec3 direction) {
            var v = sub.logicalPose().orientation().transformInverse(new Vector3d(direction.x,direction.y,direction.z));
            return (float)Math.toDegrees(Math.atan2(v.x,v.z));
        }
        Vec3 transform(Vec3 point) {
            return vec(sub.logicalPose().transformPosition(new Vector3d(point.x, point.y, point.z)));
        }
        // Plot blocks are deliberately excluded. Read the main-world cells directly
        // and conservatively reject overlapping foreign sublevels.
        boolean clearEntry(Vec3 start, Vec3 end) {
            var box = new AABB(transform(start),transform(end)).inflate(.25,.35,.25);
            for (var other : SubLevelContainer.getContainer(level).getAllSubLevels()) {
                if (other==sub) continue;
                var b=other.boundingBox();
                if (box.intersects(b.minX(),b.minY(),b.minZ(),b.maxX(),b.maxY(),b.maxZ())) return false;
            }
            for (var pos : BlockPos.betweenClosed(BlockPos.containing(box.minX,box.minY,box.minZ),
                    BlockPos.containing(box.maxX,box.maxY,box.maxZ))) {
                if (!level.hasChunkAt(pos) || !level.getWorldBorder().isWithinBounds(pos)) return false;
                var state=level.getBlockState(pos);
                if (!state.isAir() && !state.getCollisionShape(level,pos).isEmpty()) return false;
            }
            return true;
        }

        AABB bounds() {
            var bounds = sub.boundingBox();
            return new AABB(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
        }
        boolean ignoresStaticTerrain() { return ignoringStaticTerrain; }
        boolean ignoreStaticTerrain(boolean ignore) {
            if (ignoringStaticTerrain == ignore) return true;
            if (sub.isRemoved()) {
                ignoringStaticTerrain = false;
                return !ignore;
            }
            if (!TerrainCollision.set(sub, ignore)) return false;
            ignoringStaticTerrain = ignore;
            return true;
        }
        boolean onTerrain() {
            if (grounded) return true;
            var bounds = bounds();
            int y = net.minecraft.util.Mth.floor(bounds.minY - .15);
            for (int x = net.minecraft.util.Mth.floor(bounds.minX); x <= bounds.maxX; x++) {
                for (int z = net.minecraft.util.Mth.floor(bounds.minZ); z <= bounds.maxZ; z++) {
                    var pos = new BlockPos(x, y, z);
                    if (level.hasChunkAt(pos) && !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty())
                        return grounded = true;
                }
            }
            return false;
        }
        void retain(boolean retain) {
            var container = SubLevelContainer.getContainer(level);
            if (retain) container.addForceLoadTicket(sub, Tickets.TYPE, Unit.INSTANCE);
            else container.removeForceLoadTicket(sub, Tickets.TYPE, Unit.INSTANCE);
        }
        void persist(CompoundTag tag) {
            var data = sub.getUserDataTag();
            if (data == null) {
                data = new CompoundTag();
                sub.setUserDataTag(data);
            }
            data.put(KEY, tag);
        }
        CompoundTag data() {
            CompoundTag data = sub.getUserDataTag();
            return data == null ? new CompoundTag() : data.getCompound(KEY);
        }
        void forget() {
            var bodies = BY_LEVEL.get(level);
            if (bodies != null) bodies.remove(id(), this);
        }
        void remove() {
            retain(false);
            SubLevelContainer.getContainer(level).removeSubLevel(sub, SubLevelRemovalReason.REMOVED);
            forget();
        }
    }

    static final class Step {
        final Body body;
        final double dt;
        final Vec3 gravity;
        final double drag;
        private final SubLevelPhysicsSystem system;

        Step(Body body, SubLevelPhysicsSystem system, double dt) {
            this.body = body;
            this.system = system;
            this.dt = dt;
            gravity = vec(DimensionPhysicsData.getGravity(system.getLevel()));
            drag = DimensionPhysicsData.getUniversalDrag(system.getLevel());
        }

        void impulse(Vec3 worldImpulsePerMass) {
            var local = body.sub.logicalPose().orientation().transformInverse(
                    new Vector3d(worldImpulsePerMass.x, worldImpulsePerMass.y, worldImpulsePerMass.z));
            local.mul(body.sub.getMassTracker().getMass());
            system.getPhysicsHandle(body.sub).applyLinearImpulse(local);
        }

        void turn(Vec3 angularAcceleration) {
            var local = body.sub.logicalPose().orientation().transformInverse(
                    new Vector3d(angularAcceleration.x, angularAcceleration.y, angularAcceleration.z)).mul(dt);
            body.sub.getMassTracker().getInertiaTensor().transform(local);
            system.getPhysicsHandle(body.sub).applyAngularImpulse(local);
        }

        void rounding(double dx, double dz) {
            var pose = body.sub.logicalPose();
            system.getPipeline().teleport(body.sub, new Vector3d(pose.position()).add(dx, 0, dz), pose.orientation());
        }
    }

    private static final class Tickets {
        static final SubLevelLoadingTicketType<Unit> TYPE = SubLevelLoadingTicketType.create(
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("createmanaindustry", "storm_geode"), Unit.CODEC);
    }

    /** Resolve once, after a Sable scene exists. Never retain a scene pointer between calls. */
    private static final class TerrainCollision {
        private static final MethodHandle SCENE_HANDLE = link();
        private static boolean missingNative;

        private static MethodHandle link() {
            try {
                var rapier = Class.forName("dev.ryanhcode.sable.physics.impl.rapier.Rapier3D", false,
                        ServerSubLevel.class.getClassLoader());
                var scene = MethodHandles.publicLookup().findStatic(rapier, "getSceneHandle",
                        MethodType.methodType(long.class, ServerLevel.class));
                var sable = ModList.get().getModContainerById("sable").orElseThrow();
                StormGeodeNative.load(rapier, sable.getModInfo().getVersion().toString());
                return scene;
            } catch (IOException | ReflectiveOperationException | LinkageError | SecurityException unavailable) {
                CreateManaIndustry.LOGGER.info("Using normal Sable geode terrain collision: {}", unavailable.getMessage());
                return null;
            }
        }

        static boolean set(ServerSubLevel body, boolean ignore) {
            var level = body.getLevel();
            if (!level.getServer().isSameThread() || SCENE_HANDLE == null || missingNative) return false;
            try {
                long scene = (long) SCENE_HANDLE.invokeExact(level);
                return StormGeodeNative.setIgnoringStaticTerrain(scene, body.getRuntimeId(), ignore);
            } catch (UnsatisfiedLinkError absent) {
                missingNative = true;
                CreateManaIndustry.LOGGER.warn("CMI geode terrain extension could not link", absent);
                return false;
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new IllegalStateException("Unable to switch the Sable terrain collision group", failure);
            }
        }
    }
}
