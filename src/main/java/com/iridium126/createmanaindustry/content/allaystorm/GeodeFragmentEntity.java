package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.registries.DeferredRegister;

/** One entity owns one debited block. Movement, bounce, quenching and placement are authoritative. */
public final class GeodeFragmentEntity extends Entity {
    private static final DeferredRegister<EntityType<?>> TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, CreateManaIndustry.MODID);
    public static final java.util.function.Supplier<EntityType<GeodeFragmentEntity>> TYPE = TYPES.register("geode_fragment",
            () -> EntityType.Builder.<GeodeFragmentEntity>of(GeodeFragmentEntity::new, MobCategory.MISC)
                    .sized(.86f, .86f).fireImmune().noSummon().clientTrackingRange(14).updateInterval(2)
                    .build(CreateManaIndustry.MODID + ":geode_fragment"));

    private static final EntityDataAccessor<BlockState> ROCK = SynchedEntityData.defineId(GeodeFragmentEntity.class, EntityDataSerializers.BLOCK_STATE);
    private static final EntityDataAccessor<Optional<UUID>> BODY = SynchedEntityData.defineId(GeodeFragmentEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<Long> RELEASE = SynchedEntityData.defineId(GeodeFragmentEntity.class, EntityDataSerializers.LONG);
    private static final EntityDataAccessor<Boolean> COLD = SynchedEntityData.defineId(GeodeFragmentEntity.class, EntityDataSerializers.BOOLEAN);
    private static final Map<MinecraftServer, Set<UUID>> ACTIVE = new WeakHashMap<>();

    private int bounces, lerpSteps;
    private double targetX, targetY, targetZ;
    private boolean spent;
    private static final int LIFETIME = 140;

    public static void register(IEventBus bus) { TYPES.register(bus); }

    private GeodeFragmentEntity(EntityType<? extends GeodeFragmentEntity> type, Level level) {
        super(type, level);
    }

    static int available(ServerLevel level) {
        return Math.max(0, ServerConfig.stormGeodeFragmentLimit - ACTIVE.getOrDefault(level.getServer(), Set.of()).size());
    }

    static boolean launch(ServerLevel level, UUID body, GeodeEjecta.Launch launch, boolean wet) {
        if (available(level) == 0 || !GeodeEjecta.eligible(launch.state())) return false;
        var entity = new GeodeFragmentEntity(TYPE.get(), level);
        var origin = launch.position().add(0, -entity.getBbHeight() * .5, 0);
        if (!level.getWorldBorder().isWithinBounds(BlockPos.containing(origin))
                || !StormBlast.loaded(level, BlockPos.containing(origin))) return false;
        entity.setPos(origin);
        entity.setDeltaMovement(launch.velocity().scale(.05));
        entity.entityData.set(ROCK, launch.state());
        entity.entityData.set(BODY, Optional.of(body));
        entity.entityData.set(RELEASE, level.getGameTime() + launch.delay());
        entity.entityData.set(COLD, wet);
        return level.addFreshEntity(entity);
    }

    @Override public void onAddedToLevel() {
        super.onAddedToLevel();
        if (level() instanceof ServerLevel server)
            ACTIVE.computeIfAbsent(server.getServer(), ignored -> new HashSet<>()).add(getUUID());
    }

    @Override public void onRemovedFromLevel() {
        if (level() instanceof ServerLevel server) {
            var ids = ACTIVE.get(server.getServer());
            if (ids != null) ids.remove(getUUID());
        }
        super.onRemovedFromLevel();
    }

    @Override protected void defineSynchedData(SynchedEntityData.Builder data) {
        data.define(ROCK, Blocks.AMETHYST_BLOCK.defaultBlockState());
        data.define(BODY, Optional.empty());
        data.define(RELEASE, Long.MAX_VALUE);
        data.define(COLD, false);
    }

    public BlockState rock() { return entityData.get(ROCK); }
    public UUID body() { return entityData.get(BODY).orElse(null); }
    public boolean cold() { return entityData.get(COLD); }
    public float age(float partial) { return (level().getGameTime() - entityData.get(RELEASE) + partial) * .05f; }
    @Override public boolean canUsePortal(boolean passengers) { return false; }
    @Override public boolean isPushedByFluid() { return false; }
    @Override public boolean ignoreExplosion(Explosion explosion) { return true; }
    @Override public boolean shouldRenderAtSqrDistance(double distance) { return distance < 224 * 224; }

    @Override public void lerpTo(double x, double y, double z, float yaw, float pitch, int steps) {
        targetX = x;
        targetY = y;
        targetZ = z;
        lerpSteps = Math.clamp(steps, 1, 2);
    }

    @Override public void tick() {
        super.tick();
        if (isRemoved()) return;
        if (!(level() instanceof ServerLevel server)) {
            if (lerpSteps > 0) lerpPositionAndRotationStep(lerpSteps--, targetX, targetY, targetZ, 0, 0);
            return;
        }
        if (spent || body() == null || !GeodeEjecta.eligible(rock())) { discard(); return; }
        // Reloading an old chunk or lowering the configured cap must not create extra slots.
        if (ACTIVE.getOrDefault(server.getServer(), Set.of()).size() > ServerConfig.stormGeodeFragmentLimit) {
            settle(server, false);
            return;
        }
        long ticks = server.getGameTime() - entityData.get(RELEASE);
        if (ticks < 0 && ticks >= -10) return;
        if (ticks < 0 || ticks >= LIFETIME) { settle(server, false); return; }
        if (isInWaterOrBubble()) entityData.set(COLD, true);
        Vec3 v = getDeltaMovement().scale(isInWater() ? .78 : .984).add(0, isInWater() ? -.016 : -.0425, 0);
        AABB sweep = getBoundingBox().expandTowards(v).inflate(.01);
        if (!server.hasChunksAt(BlockPos.containing(sweep.minX, sweep.minY, sweep.minZ),
                BlockPos.containing(sweep.maxX, sweep.maxY, sweep.maxZ)) || !server.getWorldBorder().isWithinBounds(sweep)) {
            settle(server, false);
            return;
        }
        Vec3 before = position();
        setDeltaMovement(v);
        // Vanilla clips the whole swept bounding box against voxel shapes, including thin walls.
        move(MoverType.SELF, v);
        if (!horizontalCollision && !verticalCollision) return;
        if (onGround() && (bounces >= 2 || v.lengthSqr() < .115 || isInWater())) {
            settle(server, true);
            return;
        }
        Vec3 d = position().subtract(before);
        double reflect = ++bounces <= 2 ? -.32 : 0;
        setDeltaMovement(v.x * (Math.abs(v.x - d.x) > 1e-5 ? reflect : .69),
                v.y * (verticalCollision ? reflect : .8),
                v.z * (Math.abs(v.z - d.z) > 1e-5 ? reflect : .69));
        hasImpulse = true;
    }

    private void settle(ServerLevel level, boolean grounded) {
        if (spent) return;
        spent = true;
        var pos = BlockPos.containing(getX(), getY() + .05, getZ());
        if (grounded && place(level, pos, rock(), this)) {
            AllayStormManager.navigationTerrainChanged(level, pos);
        } else if (StormBlast.loaded(level, pos)) {
            Block.popResource(level, pos, new net.minecraft.world.item.ItemStack(rock().getBlock()));
        }
        discard();
    }

    /** Recheck the destination at settlement. The source explosion never authorizes overwriting a neighbour. */
    static boolean place(ServerLevel level, BlockPos pos, BlockState state, Entity source) {
        if (!StormBlast.loaded(level, pos) || !level.getWorldBorder().isWithinBounds(pos)
                || !level.isEmptyBlock(pos) || !StormBlast.permitsTerrain(level)
                || CreateManaIndustry.SABLE_ACTIVE && StormSableBodies.inPlot(level, pos)
                || !level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
                || !state.canSurvive(level, pos) || !level.isUnobstructed(state, pos, net.minecraft.world.phys.shapes.CollisionContext.empty()))
            return false;
        var snapshot = BlockSnapshot.create(level.dimension(), level, pos);
        if (!level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE)) return false;
        if (EventHooks.onBlockPlace(source, snapshot, Direction.UP)) {
            snapshot.restore();
            return false;
        }
        level.updateNeighborsAt(pos, state.getBlock());
        return true;
    }

    @Override protected void addAdditionalSaveData(CompoundTag data) {
        data.putInt("Mineral", StormGeodeSeed.material(rock()));
        if (body() != null) data.putUUID("Geode", body());
        data.putLong("Release", entityData.get(RELEASE));
        data.putBoolean("Quenched", cold());
        data.putInt("Bounces", bounces);
        data.putBoolean("Spent", spent);
    }

    @Override protected void readAdditionalSaveData(CompoundTag data) {
        entityData.set(ROCK, switch (data.getInt("Mineral")) {
            case 1 -> Blocks.SMOOTH_BASALT.defaultBlockState();
            case 2 -> Blocks.CALCITE.defaultBlockState();
            case 3 -> Blocks.AMETHYST_BLOCK.defaultBlockState();
            default -> Blocks.AIR.defaultBlockState();
        });
        if (data.hasUUID("Geode")) entityData.set(BODY, Optional.of(data.getUUID("Geode")));
        entityData.set(RELEASE, data.getLong("Release"));
        entityData.set(COLD, data.getBoolean("Quenched"));
        bounces = data.getInt("Bounces");
        spent = data.getBoolean("Spent");
    }
}
