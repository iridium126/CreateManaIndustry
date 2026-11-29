package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;

/** Storm-only blast planning, vanilla entity response, and budgeted terrain commits. */
public final class StormBlast {
    private static final int MAX_WRITES = 2048;
    private static final long MAX_NANOS = 4_000_000;
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final Vec3[] RAYS = rays();
    private static final Map<MinecraftServer, Queue> QUEUES = new WeakHashMap<>();

    private StormBlast() {}

    public static boolean permitsTerrain(ServerLevel level) {
        return level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                && EventHooks.canEntityGrief(level, null);
    }

    static List<BlockPos> explode(ServerLevel level, Vec3 point) {
        Job job = new Job(level, point, 5, unused -> true, List.of(), false, unused -> {});
        Plan plan = begin(job) ? complete(job) : null;
        if (plan == null) return List.of();
        while (plan.advance()) {}
        plan.flushDrops();
        return List.copyOf(plan.removed);
    }

    static void enqueue(ServerLevel level, Vec3 point, float power, Predicate<BlockPos> mask,
                        List<BlockPos> extra, boolean requireTerrain, Consumer<Result> result) {
        queue(level).jobs.addLast(new Job(level, point, power, mask, extra, requireTerrain, result));
    }

    static void drain(ServerLevel level) {
        Queue queue = QUEUES.get(level.getServer());
        if (queue == null || queue.jobs.isEmpty()) return;
        int tick = level.getServer().getTickCount();
        if (queue.tick == tick) return;
        queue.tick = tick;
        long deadline = System.nanoTime() + MAX_NANOS;
        int writes = 0;
        while (!queue.jobs.isEmpty() && writes < MAX_WRITES && System.nanoTime() < deadline) {
            Job job = queue.jobs.removeFirst();
            if (!job.started) {
                job.started = true;
                if (!begin(job)) {
                    job.result.accept(new Result(false, List.of()));
                    continue;
                }
            }
            if (job.scan != null) {
                job.scan.step(job, deadline);
                if (!job.scan.done() || System.nanoTime() >= deadline) {
                    queue.jobs.addLast(job);
                    continue;
                }
            }
            if (!job.admitted) {
                job.plan = complete(job);
                job.admitted = true;
            }
            if (job.plan == null) {
                job.result.accept(new Result(false, List.of()));
                continue;
            }
            int slice = 0;
            while (job.plan.pending() && slice < 128 && writes < MAX_WRITES && System.nanoTime() < deadline) {
                job.plan.advance();
                slice++;
                writes++;
            }
            job.plan.flushDrops();
            if (!job.plan.pending()) job.result.accept(new Result(true, List.copyOf(job.plan.removed)));
            else queue.jobs.addLast(job);
        }
    }

    static void unload(ServerLevel level) {
        var queue = QUEUES.get(level.getServer());
        if (queue != null) queue.jobs.removeIf(job -> job.level == level);
    }

    static void stop(MinecraftServer server) {
        QUEUES.remove(server);
    }

    record Result(boolean accepted, List<BlockPos> removed) {}

    private static Queue queue(ServerLevel level) {
        return QUEUES.computeIfAbsent(level.getServer(), unused -> new Queue());
    }

    private static final class Queue {
        final ArrayDeque<Job> jobs = new ArrayDeque<>();
        int tick = Integer.MIN_VALUE;
    }

    private static final class Job {
        final ServerLevel level;
        final Vec3 point;
        final float power;
        final Predicate<BlockPos> mask;
        final List<BlockPos> extra;
        final boolean requireTerrain;
        final Consumer<Result> result;
        boolean started;
        boolean admitted;
        Explosion context;
        RayScan scan;
        Plan plan;

        Job(ServerLevel level, Vec3 point, float power, Predicate<BlockPos> mask, List<BlockPos> extra,
            boolean requireTerrain, Consumer<Result> result) {
            this.level = level;
            this.point = point;
            this.power = power;
            this.mask = mask;
            this.extra = extra;
            this.requireTerrain = requireTerrain;
            this.result = result;
        }
    }

    private static boolean begin(Job job) {
        ServerLevel level = job.level;
        boolean terrain = permitsTerrain(level);
        if (job.requireTerrain && !terrain) return false;
        var interaction = !terrain ? Explosion.BlockInteraction.KEEP
                : level.getGameRules().getBoolean(GameRules.RULE_MOB_EXPLOSION_DROP_DECAY)
                    ? Explosion.BlockInteraction.DESTROY_WITH_DECAY : Explosion.BlockInteraction.DESTROY;
        // The vanilla context is consumed by loot, block callbacks, damage sources and NeoForge events.
        var point = job.point;
        job.context = new Explosion(level, null, point.x, point.y, point.z, job.power, false, interaction);
        if (EventHooks.onExplosionStart(level, job.context)) return false;
        level.gameEvent(null, GameEvent.EXPLODE, point);
        if (terrain) job.scan = new RayScan(level, job.power);
        return true;
    }

    private static Plan complete(Job job) {
        ServerLevel level = job.level;
        Explosion context = job.context;
        Vec3 point = job.point;
        float power = job.power;
        var affected = context.getToBlow();
        if (job.scan != null) {
            while (!job.scan.done()) job.scan.step(job, Long.MAX_VALUE);
            job.scan = null;
            for (BlockPos pos : job.extra) if (loaded(level, pos) && job.mask.test(pos)) affected.add(pos);
        }
        var candidates = new LongOpenHashSet();
        for (BlockPos pos : affected) candidates.add(pos.asLong());
        var entities = entities(level, context, point, power);
        var blocks = new ArrayList<BlockPos>(affected.size());
        var approved = new LongOpenHashSet();
        for (BlockPos pos : affected) {
            long key = pos.asLong();
            if (candidates.contains(key) && approved.add(key)) blocks.add(pos.immutable());
        }
        if (job.requireTerrain && (!permitsTerrain(level)
                || !job.extra.isEmpty() && job.extra.stream().anyMatch(pos -> !approved.contains(pos.asLong()))
                || !candidates.isEmpty() && approved.isEmpty())) return null;
        affectEntities(level, context, point, power, entities);
        return new Plan(level, context, blocks, approved, job.mask, point, power);
    }

    private static final class RayScan {
        final Long2FloatOpenHashMap resistance = new Long2FloatOpenHashMap();
        final LongOpenHashSet added = new LongOpenHashSet();
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final float[] energies = new float[RAYS.length];
        int next;

        RayScan(ServerLevel level, float power) {
            resistance.defaultReturnValue(Float.NaN);
            for (int i = 0; i < energies.length; i++) energies[i] = power * (.7f + level.random.nextFloat() * .6f);
        }

        boolean done() { return next >= RAYS.length; }

        void step(Job job, long deadline) {
            int until = Math.min(RAYS.length, next + 160);
            while (next < until && System.nanoTime() < deadline) {
                cast(job, RAYS[next], energies[next]);
                next++;
            }
        }

        private void cast(Job job, Vec3 ray, float energy) {
            ServerLevel level = job.level;
            double x = job.point.x, y = job.point.y, z = job.point.z;
            long previous = Long.MIN_VALUE;
            for (; energy > 0; energy -= .22500001f) {
                pos.set(x, y, z);
                long key = pos.asLong();
                x += ray.x;
                y += ray.y;
                z += ray.z;
                if (key == previous) continue;
                previous = key;
                float cost = resistance.get(key);
                if (Float.isNaN(cost)) {
                    if (!loaded(level, pos)) cost = Float.POSITIVE_INFINITY;
                    else {
                        var block = level.getBlockState(pos);
                        // Water and lava transmit the wave. Their surrounding rock still absorbs it.
                        cost = block.isAir() || block.liquid() ? 0
                                : (block.getExplosionResistance(level, pos, job.context) + .3f) * .3f;
                    }
                    resistance.put(key, cost);
                }
                energy -= cost;
                if (energy <= 0) break;
                if (cost != 0 && !added.contains(key) && job.mask.test(pos)) {
                    added.add(key);
                    job.context.getToBlow().add(pos.immutable());
                }
            }
        }
    }

    private static Vec3[] rays() {
        var directions = new ArrayList<Vec3>();
        for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
            if (x != 0 && x != 15 && y != 0 && y != 15 && z != 0 && z != 15) continue;
            directions.add(new Vec3(x / 15f * 2f - 1f, y / 15f * 2f - 1f, z / 15f * 2f - 1f)
                    .normalize().scale((double) .3f));
        }
        return directions.toArray(Vec3[]::new);
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return level.isInWorldBounds(pos) && level.hasChunkAt(pos);
    }

    private static List<net.minecraft.world.entity.Entity> entities(ServerLevel level, Explosion context, Vec3 point, float power) {
        float diameter = 2 * power;
        var bounds = new AABB(Mth.floor(point.x - diameter - 1), Mth.floor(point.y - diameter - 1),
                Mth.floor(point.z - diameter - 1), Mth.floor(point.x + diameter + 1),
                Mth.floor(point.y + diameter + 1), Mth.floor(point.z + diameter + 1));
        var entities = level.getEntities(null, bounds);
        EventHooks.onExplosionDetonate(level, context, entities, diameter);
        return entities;
    }

    private static void affectEntities(ServerLevel level, Explosion context, Vec3 point, float power,
                                       List<net.minecraft.world.entity.Entity> entities) {
        float diameter = 2 * power;
        var damage = Explosion.getDefaultDamageSource(level, null);
        for (var entity : entities) {
            if (entity.ignoreExplosion(context)) continue;
            double distance = Math.sqrt(entity.distanceToSqr(point)) / diameter;
            if (distance > 1) continue;
            double y = entity instanceof PrimedTnt ? entity.getY() : entity.getEyeY();
            var direction = new Vec3(entity.getX() - point.x, y - point.y, entity.getZ() - point.z);
            double length = direction.length();
            if (length == 0) continue;
            double exposure = (1 - distance) * Explosion.getSeenPercent(point, entity);
            entity.hurt(damage, (float) ((exposure * exposure + exposure) / 2 * 7 * diameter + 1));
            double knockback = (1 - distance) * Explosion.getSeenPercent(point, entity);
            if (entity instanceof LivingEntity living)
                knockback *= 1 - living.getAttributeValue(Attributes.EXPLOSION_KNOCKBACK_RESISTANCE);
            Vec3 velocity = EventHooks.getExplosionKnockback(level, context, entity, direction.scale(knockback / length));
            entity.setDeltaMovement(entity.getDeltaMovement().add(velocity));
            if (entity instanceof Player player && !player.isSpectator() && (!player.isCreative() || !player.getAbilities().flying))
                context.getHitPlayers().put(player, velocity);
            entity.onExplosionHit(null);
        }
        for (var player : level.players()) if (player.distanceToSqr(point) < 4096) {
            player.connection.send(new ClientboundExplodePacket(point.x, point.y, point.z, power, List.of(),
                    context.getHitPlayers().get(player), context.getBlockInteraction(),
                    ParticleTypes.EXPLOSION, ParticleTypes.EXPLOSION_EMITTER, SoundEvents.GENERIC_EXPLODE));
        }
    }

    private static final class Plan {
        final ServerLevel level;
        final Explosion context;
        final List<BlockPos> blocks;
        final Predicate<BlockPos> mask;
        final net.minecraft.world.level.block.state.BlockState[] initial;
        final ArrayList<BlockPos> removed = new ArrayList<>();
        final LongOpenHashSet reported = new LongOpenHashSet();
        final Map<BlockPos, FluidState> refill;
        final ArrayDeque<Map.Entry<BlockPos, FluidState>> fill = new ArrayDeque<>();
        final Map<Item, Drop> mergeable = new HashMap<>();
        final ArrayList<Drop> drops = new ArrayList<>();
        int index;

        Plan(ServerLevel level, Explosion context, List<BlockPos> blocks, LongOpenHashSet approved,
             Predicate<BlockPos> mask, Vec3 point, float power) {
            this.level = level;
            this.context = context;
            this.blocks = blocks;
            this.mask = mask;
            initial = new net.minecraft.world.level.block.state.BlockState[blocks.size()];
            for (int i = 0; i < blocks.size(); i++) initial[i] = level.getBlockState(blocks.get(i));
            refill = fluids(level, blocks, approved, mask, point, power);
            if (blocks.isEmpty()) fill.addAll(refill.entrySet());
        }

        boolean pending() {
            return index < blocks.size() || !fill.isEmpty();
        }

        boolean advance() {
            if (index < blocks.size()) {
                BlockPos pos = blocks.get(index++);
                if (loaded(level, pos) && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING) && mask.test(pos)) {
                    var state = level.getBlockState(pos);
                    if (state == initial[index - 1] && !state.isAir() && !state.liquid()) {
                        int nearby = 0;
                        for (var direction : DIRECTIONS) {
                            if (collider(pos.relative(direction))) nearby |= 1 << direction.ordinal();
                        }
                        boolean solid = collider(pos);
                        state.onExplosionHit(level, pos, context, this::drop);
                        if (solid) report(pos);
                        for (var direction : DIRECTIONS) {
                            if ((nearby & (1 << direction.ordinal())) != 0) report(pos.relative(direction));
                        }
                    }
                }
                if (index == blocks.size()) fill.addAll(refill.entrySet());
            } else if (!fill.isEmpty()) {
                var entry = fill.removeFirst();
                BlockPos pos = entry.getKey();
                if (loaded(level, pos) && level.isEmptyBlock(pos) && mask.test(pos)
                        && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING))
                    level.setBlockAndUpdate(pos, entry.getValue().createLegacyBlock());
            }
            return pending();
        }

        private boolean collider(BlockPos pos) {
            return loaded(level, pos) && !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
        }

        private void report(BlockPos pos) {
            if (!collider(pos) && reported.add(pos.asLong())) removed.add(pos);
        }

        private record Drop(BlockPos position, ItemStack stack) {}

        private void drop(ItemStack stack, BlockPos at) {
            if (stack.isEmpty()) return;
            var previous = mergeable.get(stack.getItem());
            int count = Math.min(stack.getMaxStackSize(), 16);
            if (previous != null && previous.stack.getCount() < count
                    && ItemStack.isSameItemSameComponents(previous.stack, stack)) {
                int amount = Math.min(count - previous.stack.getCount(), stack.getCount());
                previous.stack.grow(amount);
                stack.shrink(amount);
                if (stack.isEmpty()) return;
            }
            var drop = new Drop(at.immutable(), stack);
            drops.add(drop);
            mergeable.put(stack.getItem(), drop);
        }

        void flushDrops() {
            for (Drop drop : drops) Block.popResource(level, drop.position, drop.stack);
            drops.clear();
            mergeable.clear();
        }
    }

    private record FluidHead(BlockPos pos, FluidState fluid) {}

    private static Map<BlockPos, FluidState> fluids(ServerLevel level, List<BlockPos> blocks, LongOpenHashSet approved,
                                                    Predicate<BlockPos> mask, Vec3 center, float power) {
        if (blocks.isEmpty()) return Map.of();
        var seeds = new ArrayList<FluidHead>();
        var seenSeeds = new LongOpenHashSet();
        for (BlockPos block : blocks) for (var direction : DIRECTIONS) {
            BlockPos pos = block.relative(direction);
            if (!seenSeeds.add(pos.asLong()) || !loaded(level, pos)) continue;
            var fluid = level.getFluidState(pos);
            if (fluid.isSource() && (fluid.is(net.minecraft.tags.FluidTags.WATER) || fluid.is(net.minecraft.tags.FluidTags.LAVA))
                    && level.getBlockState(pos).liquid()) seeds.add(new FluidHead(pos, fluid));
        }
        if (seeds.isEmpty()) return Map.of();
        seeds.sort(Comparator.comparingInt((FluidHead source) -> source.pos.getY()).reversed());
        var refill = new HashMap<BlockPos, FluidState>();
        var seen = new LongOpenHashSet();
        var queue = new ArrayDeque<BlockPos>();
        double reach = power * 1.75;
        double reachSquared = reach * reach;
        for (var seed : seeds) {
            queue.add(seed.pos);
            while (!queue.isEmpty()) {
                BlockPos pos = queue.removeFirst();
                for (var direction : DIRECTIONS) {
                    BlockPos neighbor = pos.relative(direction);
                    if (neighbor.getY() > seed.pos.getY() || neighbor.distToCenterSqr(center.x, center.y, center.z) > reachSquared
                            || seen.contains(neighbor.asLong()) || !loaded(level, neighbor) || !mask.test(neighbor)) continue;
                    var state = level.getBlockState(neighbor);
                    boolean cavity = approved.contains(neighbor.asLong());
                    if (!cavity && state.getFluidState().getType() != seed.fluid.getType()) continue;
                    seen.add(neighbor.asLong());
                    if (approved.contains(neighbor.asLong())) refill.put(neighbor, seed.fluid);
                    queue.addLast(neighbor);
                }
            }
        }
        return refill;
    }
}
