package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastImpulsePacket;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Facade for all storm blast execution.
 *
 * <ul>
 *   <li>Beam path ({@link BeamJob}): analytic {@link BlastShape.BeamShape} committed through
 *       {@link BlastCommit}, preserving the vanilla {@link Explosion} event and entity contract.</li>
 *   <li>Geode path ({@link #impactNow}): body cleanup, drops, entity response and the IMPACT
 *       announcement all happen on the impact tick; only terrain is committed across ticks.</li>
 * </ul>
 *
 * <p>{@link #drain(MinecraftServer)} is the single tick entry point and also owns water refills,
 * deferred body cleanup and unload cancellation. All jobs share an 8 ms maximum clock budget per tick;
 * hot per-cell loops sample that clock once every {@value #CLOCK_STRIDE} cells.
 */
public final class StormBlast {
    private static final long TICK_BUDGET_NANOS = 8_000_000;
    /** Hot loops batch clock samples; the worst-case overshoot past the deadline stays below this. */
    static final int CLOCK_STRIDE = 64;

    private static final Map<MinecraftServer, Queue> QUEUES = new WeakHashMap<>();
    interface Worksite {
        boolean protects(BlockPos pos);
        void changed(BlockPos pos);
    }

    private static final Map<ServerLevel, Worksite> WORKSITES = new java.util.IdentityHashMap<>();

    static void protect(ServerLevel level, Worksite excavation) {
        if (excavation == null) WORKSITES.remove(level);
        else WORKSITES.put(level, excavation);
    }

    static boolean protectedCell(ServerLevel level, BlockPos pos) {
        var worksite = WORKSITES.get(level);
        return worksite != null && worksite.protects(pos);
    }

    static void terrainChanged(ServerLevel level, BlockPos pos) {
        var worksite = WORKSITES.get(level);
        if (worksite != null) worksite.changed(pos);
    }

    private StormBlast() {}

    // ---------------------------------------------------------------------------------------
    // Public entry points
    // ---------------------------------------------------------------------------------------

    static boolean permitsTerrain(ServerLevel level) {
        return level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                && EventHooks.canEntityGrief(level, null);
    }

    static List<BlockPos> explode(ServerLevel level, Vec3 point) {
        return explodeBeam(level, point, null);
    }

    static List<BlockPos> explodeBeam(ServerLevel level, BlockHitResult hit) {
        return explodeBeam(level, hit.getLocation(), hit);
    }

    private static List<BlockPos> explodeBeam(ServerLevel level, Vec3 point, BlockHitResult hit) {
        var job = new BeamJob(level, point, 5, unused -> true, false, hit, unused -> {});
        if (!job.begin() || !job.prepare()) return List.of();
        if (job.finished) return List.of();
        while (!job.commit.drain(() -> true)) {
            // Synchronous callers run the whole commit before returning.
        }
        return List.copyOf(job.commit.removed());
    }

    /**
     * Runs the geode impact synchronously except for the terrain commit. The result is accepted on
     * the impact tick; callers that need terrain completion can use the returned commit handle.
     */
    static BlastCommit impactNow(ServerLevel level, Vec3 point, GeodeImpactProfile profile, Predicate<BlockPos> mask,
                                 BodyPlan body, Consumer<Result> result) {
        return StormBlastImpact.run(level, point, profile, mask, body, result);
    }

    static void enqueueBeam(ServerLevel level, BlockHitResult hit, Predicate<BlockPos> mask,
                            boolean requireTerrain, Consumer<Result> result) {
        enqueueBeam(level,hit,mask,requireTerrain,null,result);
    }

    static void enqueueBeam(ServerLevel level, BlockHitResult hit, Predicate<BlockPos> mask,
                            boolean requireTerrain, StormDrillLoot drill, Consumer<Result> result) {
        enqueueBeam(level, hit, mask, requireTerrain, drill, false, result);
    }

    static void enqueueBeam(ServerLevel level, BlockHitResult hit, Predicate<BlockPos> mask,
                            boolean requireTerrain, StormDrillLoot drill, boolean precision, Consumer<Result> result) {
        var job = new BeamJob(level,hit.getLocation(),5,mask,requireTerrain,hit,result);
        // Only the physically contacted block may use the precision cut. It
        // must survive the explosion event and the expected-state check.
        if (precision) job.directHit = hit.getBlockPos().immutable();
        job.drill = drill;
        queue(level).work.addLast(job);
    }

    static boolean refillGeode(ServerLevel level, LongSet footprint, Runnable finished) {
        var cells = new ArrayList<BlockPos>();
        var air = new LongOpenHashSet();
        for (long key : footprint) {
            var pos = BlockPos.of(key);
            if (loaded(level, pos) && level.isEmptyBlock(pos)) {
                cells.add(pos);
                air.add(key);
            }
        }
        var refill = BlastWater.breadthFirst(level, cells, air, pos -> footprint.contains(pos.asLong()));
        if (refill.isEmpty()) return false;
        queue(level).work.addLast(new Work.Refill(level, refill.entrySet().iterator(), finished));
        return true;
    }

    // ---------------------------------------------------------------------------------------
    // Queue scheduling
    // ---------------------------------------------------------------------------------------

    static void drain(ServerLevel level) {
        drain(level.getServer());
    }

    static Map<ServerLevel, LinkedHashSet<BlockPos>> drain(MinecraftServer server) {
        return drain(server, System::nanoTime);
    }

    static Map<ServerLevel, LinkedHashSet<BlockPos>> drain(MinecraftServer server, LongSupplier clock) {
        Queue queue = QUEUES.get(server);
        if (queue == null || queue.work.isEmpty() && queue.pending.isEmpty()) return Map.of();
        int tick = server.getTickCount();
        if (queue.tick == tick) return Map.of();
        queue.tick = tick;
        var cleared = new LinkedHashMap<ServerLevel, LinkedHashSet<BlockPos>>();
        queue.pending.forEach((level, cells) -> cleared.put(level, new LinkedHashSet<>(cells)));
        queue.pending.clear();
        long started = clock.getAsLong();
        BooleanSupplier timeLeft = new TickBudget(clock, started, server.getAverageTickTimeNanos() > 42_000_000 ? 4_000_000 : TICK_BUDGET_NANOS);
        int remaining = queue.work.size();
        while (remaining-- > 0 && !queue.work.isEmpty() && timeLeft.getAsBoolean()) {
            Work work = queue.work.removeFirst();
            boolean finished = switch (work) {
                case BeamJob beam -> beam.drain(timeLeft);
                case BlastCommit commit -> {
                    commit.reportTo(pos -> cleared.computeIfAbsent(commit.level(), unused -> new LinkedHashSet<>()).add(pos));
                    yield commit.drain(timeLeft);
                }
                case Work.Refill refill -> refill.drain(timeLeft);
                case StormBlastImpact.BodyJob body -> body.drain(timeLeft);
            };
            if (!finished) {
                if (work instanceof BlastCommit commit && commit.radial()) {
                    queue.work.addLast(work);
                    continue;
                }
                queue.work.addFirst(work);
                break;
            }
        }
        cleared.forEach((level, cells) -> cells.removeIf(pos -> !loaded(level, pos) || !level.isEmptyBlock(pos)));
        return cleared;
    }

    static void unload(ServerLevel level) {
        WORKSITES.remove(level);
        var queue = QUEUES.get(level.getServer());
        if (queue == null) return;
        var iterator = queue.work.iterator();
        while (iterator.hasNext()) {
            Work work = iterator.next();
            if (work.level() != level) continue;
            work.cancel();
            iterator.remove();
        }
    }

    static void stop(MinecraftServer server) {
        WORKSITES.keySet().removeIf(level -> level.getServer() == server);
        var queue = QUEUES.remove(server);
        if (queue == null) return;
        for (Work work : queue.work) work.cancel();
    }

    static void enqueue(ServerLevel level, Work work) {
        queue(level).work.addLast(work);
    }

    static void pending(ServerLevel level, BlockPos pos) {
        queue(level).pending.computeIfAbsent(level, unused -> new LinkedHashSet<>()).add(pos.immutable());
    }

    private static Queue queue(ServerLevel level) {
        return QUEUES.computeIfAbsent(level.getServer(), unused -> new Queue());
    }

    record Result(boolean accepted, List<BlockPos> removed) {}

    /** Body blocks plus the completion and announcement callbacks for one geode impact. */
    record BodyPlan(List<BlockPos> blocks, long seed, Runnable finishBody, Runnable announce,
                    boolean decorate, Predicate<BlockPos> plot, GeodeEjecta ejecta) {
        BodyPlan(List<BlockPos> blocks, long seed, Runnable finishBody, Runnable announce) {
            this(blocks,seed,finishBody,announce,true,null,null);
        }
        BodyPlan(List<BlockPos> blocks, Runnable finishBody, Runnable announce) {
            this(blocks, ThreadLocalRandom.current().nextLong(), finishBody, announce);
        }
    }

    private static final class Queue {
        final ArrayDeque<Work> work = new ArrayDeque<>();
        final Map<ServerLevel, LinkedHashSet<BlockPos>> pending = new LinkedHashMap<>();
        int tick = Integer.MIN_VALUE;
    }

    /**
     * Tick deadline shared by every job in a drain pass. Hot loops call this once per cell, so the
     * clock is sampled only every {@link #CLOCK_STRIDE} calls and the last sample is reused in
     * between. That trades a bounded overshoot for a far cheaper per-cell check.
     */
    static final class TickBudget implements BooleanSupplier {
        private final LongSupplier clock;
        private final long started, budget;
        private int stride = 1;
        private int cells = BlastCommit.CELLS_PER_TICK;
        private boolean open = true;

        TickBudget(LongSupplier clock, long started) {
            this(clock, started, TICK_BUDGET_NANOS);
        }

        TickBudget(LongSupplier clock, long started, long budget) {
            this.budget = budget;
            this.clock = clock;
            this.started = started;
        }

        boolean takeCell() { return cells-- > 0; }

        @Override
        public boolean getAsBoolean() {
            if (cells <= 0) return false;
            if (--stride > 0) return open;
            stride = CLOCK_STRIDE;
            return open = clock.getAsLong() - started < budget;
        }
    }

    sealed interface Work permits Work.Refill, BeamJob, BlastCommit, StormBlastImpact.BodyJob {
        ServerLevel level();

        default void cancel() {}

        record Refill(ServerLevel level, Iterator<Map.Entry<BlockPos, FluidState>> entries,
                      Runnable finished) implements Work {
            boolean drain(BooleanSupplier timeLeft) {
                while (entries.hasNext() && timeLeft.getAsBoolean()) BlastWater.place(level, entries.next(), unused -> true);
                if (entries.hasNext()) return false;
                finished.run();
                return true;
            }

            @Override
            public void cancel() {
                finished.run();
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Shared vanilla explosion response
    // ---------------------------------------------------------------------------------------

    static Explosion createExplosion(ServerLevel level, Vec3 point, float power, boolean terrain) {
        var interaction = !terrain ? Explosion.BlockInteraction.KEEP
                : level.getGameRules().getBoolean(GameRules.RULE_MOB_EXPLOSION_DROP_DECAY)
                    ? Explosion.BlockInteraction.DESTROY_WITH_DECAY : Explosion.BlockInteraction.DESTROY;
        return new Explosion(level, null, point.x, point.y, point.z, power, false, interaction);
    }

    static boolean loaded(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.hasChunkAt(pos);
    }

    static List<Entity> entities(ServerLevel level, Explosion context, Vec3 point, float power) {
        float diameter = 2 * power;
        var bounds = new AABB(Mth.floor(point.x - diameter - 1), Mth.floor(point.y - diameter - 1),
                Mth.floor(point.z - diameter - 1), Mth.floor(point.x + diameter + 1),
                Mth.floor(point.y + diameter + 1), Mth.floor(point.z + diameter + 1));
        var entities = level.getEntities(null, bounds);
        EventHooks.onExplosionDetonate(level, context, entities, diameter);
        return entities;
    }

    /** Condition for the hidden geode-impact advancement: fatal blast while above half health. */
    static boolean isHighHealthGeodeKill(float healthBefore, float maxHealth, boolean wasAlive, boolean aliveAfter) {
        return wasAlive && !aliveAfter && healthBefore > maxHealth * 0.5f;
    }

    static void affectEntities(ServerLevel level, Explosion context, Vec3 point, float power,
                               List<Entity> entities) {
        affectEntities(level, context, point, power, entities, null);
    }

    static void affectEntities(ServerLevel level, Explosion context, Vec3 point, float power,
                               List<Entity> entities, Consumer<ServerPlayer> geodeHighHealthKill) {
        float diameter = 2 * power;
        var damage = Explosion.getDefaultDamageSource(level, null);
        for (var entity : entities) {
            if (entity.level() != level || !entity.isAlive() || entity.ignoreExplosion(context)) continue;
            double distance = Math.sqrt(entity.distanceToSqr(point)) / diameter;
            if (distance > 1) continue;
            double y = entity instanceof PrimedTnt ? entity.getY() : entity.getEyeY();
            var direction = new Vec3(entity.getX() - point.x, y - point.y, entity.getZ() - point.z);
            double length = direction.length();
            if (length == 0) continue;
            double exposure = (1 - distance) * Explosion.getSeenPercent(point, entity);
            float amount = (float) ((exposure * exposure + exposure) / 2 * 7 * diameter + 1);
            if (geodeHighHealthKill != null && entity instanceof ServerPlayer player) {
                float healthBefore = player.getHealth();
                float maxHealth = player.getMaxHealth();
                boolean wasAlive = player.isAlive();
                entity.hurt(damage, amount);
                if (isHighHealthGeodeKill(healthBefore, maxHealth, wasAlive, player.isAlive())) {
                    geodeHighHealthKill.accept(player);
                }
            } else {
                entity.hurt(damage, amount);
            }
            double knockback = (1 - distance) * Explosion.getSeenPercent(point, entity);
            if (entity instanceof LivingEntity living)
                knockback *= 1 - living.getAttributeValue(Attributes.EXPLOSION_KNOCKBACK_RESISTANCE);
            Vec3 velocity = EventHooks.getExplosionKnockback(level, context, entity, direction.scale(knockback / length));
            entity.setDeltaMovement(entity.getDeltaMovement().add(velocity));
            if (entity instanceof Player player && !player.isSpectator() && (!player.isCreative() || !player.getAbilities().flying))
                context.getHitPlayers().put(player, velocity);
            entity.onExplosionHit(null);
        }
        var impulse = new ClientboundStormBlastImpulsePacket(level.dimension().location(), point, power);
        for (var player : level.players()) if (player.distanceToSqr(point) < 4096) {
            player.connection.send(new ClientboundExplodePacket(point.x, point.y, point.z, power, List.of(),
                    context.getHitPlayers().get(player), context.getBlockInteraction(),
                    ParticleTypes.EXPLOSION, ParticleTypes.EXPLOSION_EMITTER, SoundEvents.GENERIC_EXPLODE));
            if (player.connection.isAcceptingMessages() && player.connection.hasChannel(ClientboundStormBlastImpulsePacket.TYPE))
                PacketDistributor.sendToPlayer(player, impulse);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Beam path
    // ---------------------------------------------------------------------------------------

    static final class BeamJob implements Work {
        final ServerLevel level;
        final Vec3 point;
        final float power;
        final Predicate<BlockPos> mask;
        final boolean requireTerrain;
        final Consumer<Result> result;
        BlockPos directHit;
        Explosion context;
        BlastShape shape;
        StormDrillLoot drill;
        BlastCommit commit;
        boolean started, finished;

        BeamJob(ServerLevel level, Vec3 point, float power, Predicate<BlockPos> mask, boolean requireTerrain,
                BlockHitResult hit, Consumer<Result> result) {
            this.level = level;
            this.point = point;
            this.power = power;
            this.mask = mask;
            this.requireTerrain = requireTerrain;
            this.result = result;
            BlockPos direct = null;
            if (hit != null) {
                var pos = hit.getBlockPos();
                if (loaded(level, pos) && level.getBlockState(pos).is(Blocks.OBSIDIAN)) direct = pos.immutable();
            }
            this.directHit = direct;
        }

        @Override
        public ServerLevel level() {
            return level;
        }

        boolean begin() {
            boolean terrain = permitsTerrain(level);
            if (requireTerrain && !terrain) return false;
            context = createExplosion(level, point, power, terrain);
            if (EventHooks.onExplosionStart(level, context)) return false;
            level.gameEvent(null, GameEvent.EXPLODE, point);
            return true;
        }

        boolean prepare() {
            if (!permitsTerrain(level)) {
                var entities = entities(level, context, point, power);
                affectEntities(level, context, point, power, entities);
                result.accept(new Result(true, List.of()));
                finished = true;
                return true;
            }
            shape = BlastShape.beam(point, power, level.random.nextLong());
            var plan = BlastSections.plan(level, shape);
            var expected = new Long2ObjectOpenHashMap<BlockState>();
            var affected = context.getToBlow();
            plan.forEach(pos -> {
                if (protectedCell(level, pos) || !mask.test(pos)) return;
                expected.put(pos.asLong(), level.getBlockState(pos));
                affected.add(pos);
            });
            var entities = entities(level, context, point, power);
            for (var pos : affected) plan.approve(pos);
            affected.clear();
            if (requireTerrain && !expected.isEmpty() && plan.approved() == 0) return false;
            affectEntities(level, context, point, power, entities);
            commit = new BlastCommit(level, context, shape, plan, mask, directHit, expected, result);
            commit.drops.drill = drill;
            return true;
        }

        boolean drain(BooleanSupplier timeLeft) {
            if (!started) {
                started = true;
                if (!begin()) {
                    result.accept(new Result(false, List.of()));
                    return true;
                }
            }
            if (finished) return true;
            if (commit == null) {
                if (!prepare()) {
                    result.accept(new Result(false, List.of()));
                    return true;
                }
                if (finished) return true;
            }
            if (!commit.drain(timeLeft)) return false;
            finished = true;
            return true;
        }

        @Override
        public void cancel() {
            if (!finished && commit != null) commit.cancel();
            else if (!finished) result.accept(new Result(false, List.of()));
        }
    }

}
