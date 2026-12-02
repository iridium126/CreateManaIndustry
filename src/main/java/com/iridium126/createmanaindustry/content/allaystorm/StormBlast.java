package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastImpulsePacket;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.network.PacketDistributor;

/** Storm-only blast planning, vanilla entity response, and budgeted terrain commits. */
public final class StormBlast {
    private static final long MAX_NANOS = 5_000_000;
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final Direction[] CRATER_FACES = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
    };
    private static final Vec3[] RAYS = rays();
    private static final Map<MinecraftServer, Queue> QUEUES = new WeakHashMap<>();

    private StormBlast() {}

    public static boolean permitsTerrain(ServerLevel level) {
        return level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                && EventHooks.canEntityGrief(level, null);
    }

    static List<BlockPos> explode(ServerLevel level, Vec3 point) {
        return explode(new Job(level, point, 5, unused -> true, false, null, null, unused -> {}));
    }

    static List<BlockPos> explodeBeam(ServerLevel level, BlockHitResult hit) {
        return explode(new Job(level, hit.getLocation(), 5, unused -> true, false, hit, null, unused -> {}));
    }

    private static List<BlockPos> explode(Job job) {
        if (!begin(job)) return List.of();
        if (job.scan != null) job.scan.step(job, () -> true);
        Plan plan = complete(job);
        if (plan == null) return List.of();
        while (plan.pending()) plan.advance(null);
        plan.flushDrops();
        return List.copyOf(plan.removed);
    }

    record GeodeImpact(List<BlockPos> blocks, long debrisSeed, BooleanSupplier active,
                       Runnable finishBody, Runnable announce) {
        GeodeImpact(List<BlockPos> blocks, BooleanSupplier active, Runnable finishBody, Runnable announce) {
            this(blocks, ThreadLocalRandom.current().nextLong(), active, finishBody, announce);
        }
    }

    static void enqueueGeodeImpact(ServerLevel level, Vec3 point, float power, Predicate<BlockPos> mask,
                                   GeodeImpact impact, Consumer<Result> result) {
        queue(level).work.addLast(new Job(level, point, power, mask, true, null, impact, result));
    }

    static void enqueueBeam(ServerLevel level, BlockHitResult hit, Predicate<BlockPos> mask,
                            boolean requireTerrain, Consumer<Result> result) {
        queue(level).work.addLast(new Job(level, hit.getLocation(), 5, mask, requireTerrain, hit, null, result));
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
        var refill = waterRefill(level, cells, air, pos -> footprint.contains(pos.asLong()));
        if (refill.isEmpty()) return false;
        queue(level).work.addLast(new Refill(level, refill.entrySet().iterator(), finished));
        return true;
    }

    static void drain(ServerLevel level) {
        drain(level.getServer());
    }

    static Map<ServerLevel, LinkedHashSet<BlockPos>> drain(MinecraftServer server) {
        return drain(server, System::nanoTime);
    }

    static Map<ServerLevel, LinkedHashSet<BlockPos>> drain(MinecraftServer server, LongSupplier clock) {
        Queue queue = QUEUES.get(server);
        if (queue == null || queue.work.isEmpty()) return Map.of();
        int tick = server.getTickCount();
        if (queue.tick == tick) return Map.of();
        queue.tick = tick;
        var cleared = new LinkedHashMap<ServerLevel, LinkedHashSet<BlockPos>>();
        long started = clock.getAsLong();
        BooleanSupplier timeLeft = () -> clock.getAsLong() - started < MAX_NANOS;
        while (!queue.work.isEmpty() && timeLeft.getAsBoolean()) {
            Work work = queue.work.removeFirst();
            boolean finished = switch (work) {
                case Job job -> drainJob(job, timeLeft, cleared);
                case Refill refill -> refill.drain(timeLeft);
            };
            if (!finished) {
                queue.work.addFirst(work);
                break;
            }
        }
        cleared.forEach((level, cells) -> cells.removeIf(pos -> !loaded(level, pos)
                || !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()));
        return cleared;
    }

    private static boolean drainJob(Job job, BooleanSupplier timeLeft,
                                    Map<ServerLevel, LinkedHashSet<BlockPos>> cleared) {
        Plan plan = job.plan;
        if (job.impact != null && (plan == null || !plan.impactStarted) && !job.impact.active.getAsBoolean()) {
            job.result.accept(new Result(false, plan == null ? List.of() : List.copyOf(plan.removed)));
            return true;
        }
        if (!job.started) {
            job.started = true;
            if (!begin(job)) {
                job.result.accept(new Result(false, List.of()));
                return true;
            }
        }
        if (job.scan != null) {
            job.scan.step(job, timeLeft);
            if (!job.scan.done() || !timeLeft.getAsBoolean()) return false;
        }
        if (plan == null) {
            plan = job.plan = complete(job);
            if (plan == null) {
                job.result.accept(new Result(false, List.of()));
                return true;
            }
        }
        Consumer<BlockPos> report = pos -> cleared.computeIfAbsent(job.level, unused -> new LinkedHashSet<>()).add(pos);
        while (plan.pending() && timeLeft.getAsBoolean()) plan.advance(report);
        plan.flushDrops();
        if (plan.pending() || !plan.finishDebris(timeLeft)) return false;
        job.result.accept(new Result(true, List.copyOf(plan.removed)));
        return true;
    }

    static void unload(ServerLevel level) {
        var queue = QUEUES.get(level.getServer());
        if (queue != null) {
            queue.work.removeIf(work -> {
                if (work.level() != level) return false;
                if (work instanceof Refill refill) refill.finished.run();
                return true;
            });
        }
    }

    static void stop(MinecraftServer server) {
        QUEUES.remove(server);
    }

    record Result(boolean accepted, List<BlockPos> removed) {}

    private static Queue queue(ServerLevel level) {
        return QUEUES.computeIfAbsent(level.getServer(), unused -> new Queue());
    }

    private static final class Queue {
        final ArrayDeque<Work> work = new ArrayDeque<>();
        int tick = Integer.MIN_VALUE;
    }

    private sealed interface Work permits Refill, Job {
        ServerLevel level();
    }

    private record Refill(ServerLevel level, Iterator<Map.Entry<BlockPos, FluidState>> entries,
                          Runnable finished) implements Work {
        boolean drain(BooleanSupplier timeLeft) {
            while (entries.hasNext() && timeLeft.getAsBoolean()) placeWater(level, entries.next(), unused -> true);
            if (entries.hasNext()) return false;
            finished.run();
            return true;
        }
    }

    private static final class Job implements Work {
        final ServerLevel level;
        final Vec3 point;
        final float power;
        final Predicate<BlockPos> mask;
        final GeodeImpact impact;
        final boolean requireTerrain;
        final Consumer<Result> result;
        BlockPos obsidian;
        boolean started;
        Explosion context;
        RayScan scan;
        Plan plan;

        Job(ServerLevel level, Vec3 point, float power, Predicate<BlockPos> mask, boolean requireTerrain,
            BlockHitResult hit, GeodeImpact impact, Consumer<Result> result) {
            this.level = level;
            this.point = point;
            this.power = power;
            this.mask = mask;
            this.impact = impact;
            this.requireTerrain = requireTerrain;
            this.result = result;
            if (hit != null) {
                var pos = hit.getBlockPos();
                if (loaded(level, pos) && level.getBlockState(pos).is(Blocks.OBSIDIAN)) obsidian = pos.immutable();
            }
        }

        @Override public ServerLevel level() { return level; }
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
        if (terrain) {
            if (!directObsidian(job)) job.obsidian = null;
            job.scan = new RayScan(level, job.power);
        } else job.obsidian = null;
        return true;
    }

    private static boolean directObsidian(Job job) {
        var pos = job.obsidian;
        return pos != null && loaded(job.level, pos) && job.mask.test(pos)
                && job.level.getBlockState(pos).is(Blocks.OBSIDIAN);
    }

    private static Plan complete(Job job) {
        ServerLevel level = job.level;
        Explosion context = job.context;
        var affected = context.getToBlow();
        var body = job.impact == null ? LongSet.of() : new LongOpenHashSet(job.impact.blocks.size());
        if (job.scan != null) {
            job.scan = null;
            if (directObsidian(job)) affected.add(job.obsidian);
            if (job.impact != null) for (BlockPos pos : job.impact.blocks) {
                if (body.add(pos.asLong()) && loaded(level, pos)) affected.add(pos);
            }
        }
        var candidates = new LongOpenHashSet();
        for (BlockPos pos : affected) candidates.add(pos.asLong());
        var entities = entities(level, context, job.point, job.power);
        var blocks = new ArrayList<BlockPos>(affected.size());
        var bodyBlocks = new ArrayList<BlockPos>(body.size());
        var approved = new LongOpenHashSet();
        for (BlockPos pos : affected) {
            long key = pos.asLong();
            if (candidates.contains(key) && approved.add(key)) {
                (body.contains(key) ? bodyBlocks : blocks).add(pos.immutable());
            }
        }
        if (job.requireTerrain && (!permitsTerrain(level)
                || bodyBlocks.size() != body.size()
                || !candidates.isEmpty() && approved.isEmpty())) return null;
        if (job.impact == null) {
            affectEntities(level, context, job.point, job.power, entities);
            return new Plan(job, blocks, approved, 0, null, null);
        }
        if (!job.impact.active.getAsBoolean()) return null;
        candidates.removeAll(approved);
        approved.removeAll(body);
        int bodyEnd = bodyBlocks.size();
        bodyBlocks.addAll(blocks);
        return new Plan(job, bodyBlocks, approved, bodyEnd, entities, candidates);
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

        void step(Job job, BooleanSupplier timeLeft) {
            while (!done() && timeLeft.getAsBoolean()) {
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
                    else if (job.obsidian != null && key == job.obsidian.asLong()) cost = 0;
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

    private static List<Entity> entities(ServerLevel level, Explosion context, Vec3 point, float power) {
        float diameter = 2 * power;
        var bounds = new AABB(Mth.floor(point.x - diameter - 1), Mth.floor(point.y - diameter - 1),
                Mth.floor(point.z - diameter - 1), Mth.floor(point.x + diameter + 1),
                Mth.floor(point.y + diameter + 1), Mth.floor(point.z + diameter + 1));
        var entities = level.getEntities(null, bounds);
        EventHooks.onExplosionDetonate(level, context, entities, diameter);
        return entities;
    }

    private static void affectEntities(ServerLevel level, Explosion context, Vec3 point, float power,
                                       List<Entity> entities) {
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
        var impulse = new ClientboundStormBlastImpulsePacket(level.dimension().location(), point, power);
        for (var player : level.players()) if (player.distanceToSqr(point) < 4096) {
            player.connection.send(new ClientboundExplodePacket(point.x, point.y, point.z, power, List.of(),
                    context.getHitPlayers().get(player), context.getBlockInteraction(),
                    ParticleTypes.EXPLOSION, ParticleTypes.EXPLOSION_EMITTER, SoundEvents.GENERIC_EXPLODE));
            if (player.connection.isAcceptingMessages() && player.connection.hasChannel(ClientboundStormBlastImpulsePacket.TYPE))
                PacketDistributor.sendToPlayer(player, impulse);
        }
    }

    private static final class Plan {
        final Job job;
        final ServerLevel level;
        final Explosion context;
        final List<BlockPos> blocks;
        final int bodyEnd;
        final BlockState[] initial;
        final ArrayList<BlockPos> removed = new ArrayList<>();
        final LongOpenHashSet reported = new LongOpenHashSet();
        final Iterator<Map.Entry<BlockPos, FluidState>> refill;
        final Map<Item, Drop> mergeable = new HashMap<>();
        final ArrayList<Drop> drops = new ArrayList<>();
        final CraterDebris debris;
        List<Entity> impactEntities;
        boolean impactStarted;
        int index;

        Plan(Job job, List<BlockPos> blocks, LongSet approvedTerrain, int bodyEnd,
             List<Entity> impactEntities, LongSet rejected) {
            this.job = job;
            this.level = job.level;
            this.context = job.context;
            this.blocks = blocks;
            this.bodyEnd = bodyEnd;
            this.impactEntities = impactEntities;
            debris = job.impact == null ? null : new CraterDebris(job, rejected);
            initial = new BlockState[blocks.size()];
            for (int i = 0; i < blocks.size(); i++) initial[i] = level.getBlockState(blocks.get(i));
            double reachSquared = Mth.square(job.power * 1.75);
            refill = waterRefill(level, blocks.subList(bodyEnd, blocks.size()), approvedTerrain,
                    pos -> pos.distToCenterSqr(job.point.x, job.point.y, job.point.z) <= reachSquared
                            && job.mask.test(pos)).entrySet().iterator();
        }

        boolean pending() {
            return index < blocks.size() || refill.hasNext() || job.impact != null && !impactStarted;
        }

        void advance(Consumer<BlockPos> cleared) {
            if (index < bodyEnd) {
                breakBlock(cleared, true);
                if (index == bodyEnd) startImpact();
            } else if (job.impact != null && !impactStarted) {
                startImpact();
            } else if (index < blocks.size()) {
                breakBlock(cleared, false);
            } else {
                placeWater(level, refill.next(), job.mask);
            }
        }

        private void breakBlock(Consumer<BlockPos> cleared, boolean body) {
            BlockPos pos = blocks.get(index++);
            if (!loaded(level, pos) || !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)
                    || !body && !job.mask.test(pos)) return;
            var state = level.getBlockState(pos);
            if (state != initial[index - 1] || state.isAir() || state.liquid()
                    || pos.equals(job.obsidian) && !state.is(Blocks.OBSIDIAN)) return;
            int nearby = 0;
            for (var direction : DIRECTIONS) {
                if (collider(pos.relative(direction))) nearby |= 1 << direction.ordinal();
            }
            boolean solid = collider(pos);
            state.onExplosionHit(level, pos, context, this::drop);
            if (solid) report(pos, cleared);
            for (var direction : DIRECTIONS) {
                if ((nearby & (1 << direction.ordinal())) != 0) report(pos.relative(direction), cleared);
            }
        }

        private void startImpact() {
            // Spawn plot drops while Sable can still project them into the world.
            flushDrops();
            debris.next = removed.size();
            impactStarted = true;
            job.impact.finishBody.run();
            affectEntities(level, context, job.point, job.power, impactEntities);
            impactEntities = null;
            job.impact.announce.run();
        }

        boolean finishDebris(BooleanSupplier timeLeft) {
            return debris == null || debris.finish(removed, timeLeft);
        }

        private boolean collider(BlockPos pos) {
            return loaded(level, pos) && !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
        }

        private void report(BlockPos pos, Consumer<BlockPos> cleared) {
            if (!loaded(level, pos) || !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) return;
            if (reported.add(pos.asLong())) removed.add(pos);
            if (cleared != null) cleared.accept(pos);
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

    private static final class CraterDebris {
        final Job job;
        final LongSet rejected;
        final LongOpenHashSet seen = new LongOpenHashSet();
        final BlockPos.MutableBlockPos surface = new BlockPos.MutableBlockPos();
        int next;
        int face;

        CraterDebris(Job job, LongSet rejected) {
            this.job = job;
            this.rejected = rejected;
        }

        boolean finish(List<BlockPos> removed, BooleanSupplier timeLeft) {
            if (next == removed.size()) return true;
            if (!timeLeft.getAsBoolean()) return false;
            if (!permitsTerrain(job.level)) return true;
            while (next < removed.size() && timeLeft.getAsBoolean()) {
                BlockPos opening = removed.get(next);
                if (isOpening(opening)) {
                    do {
                        decorate(opening, CRATER_FACES[face++]);
                    } while (face < CRATER_FACES.length && timeLeft.getAsBoolean());
                    if (face < CRATER_FACES.length) return false;
                }
                face = 0;
                next++;
            }
            return next == removed.size();
        }

        private boolean isOpening(BlockPos opening) {
            ServerLevel level = job.level;
            if (!loaded(level, opening) || !job.mask.test(opening)) return false;
            var state = level.getBlockState(opening);
            return state.isAir() || isWater(state);
        }

        private void decorate(BlockPos opening, Direction direction) {
            surface.setWithOffset(opening, direction);
            long key = surface.asLong();
            if (!seen.add(key) || rejected.contains(key)) return;
            BlockState fragment = craterFragment(surface, job.point, job.power, job.impact.debrisSeed);
            ServerLevel level = job.level;
            if (fragment == null || !loaded(level, surface) || !job.mask.test(surface)) return;
            var ground = level.getBlockState(surface);
            if (isCraterGround(ground) && ground.getFluidState().isEmpty() && !ground.hasBlockEntity()
                    && ground.getDestroySpeed(level, surface) >= 0 && ground.isCollisionShapeFullBlock(level, surface)) {
                level.setBlockAndUpdate(surface.immutable(), fragment);
            }
        }
    }

    static BlockState craterFragment(BlockPos pos, Vec3 impact, float power, long seed) {
        double distance = Math.sqrt(pos.distToCenterSqr(impact.x, impact.y, impact.z));
        double chance = .25 - .20 * Math.min(1, distance / (power * 1.75));
        long sample = HashCommon.murmurHash3(seed ^ pos.asLong());
        if ((sample >>> 32) * 0x1.0p-32 >= chance) return null;
        return (sample & 0xFFFF_FFFFL) < 0xC000_0000L
                ? Blocks.SMOOTH_BASALT.defaultBlockState() : Blocks.CALCITE.defaultBlockState();
    }

    private static boolean isCraterGround(BlockState state) {
        return state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA)
                || state.is(Blocks.GRAVEL) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.END_STONE);
    }

    private record FluidHead(BlockPos pos, FluidState fluid) {}

    private static boolean isWater(BlockState state) {
        return state.liquid() && state.getFluidState().is(FluidTags.WATER);
    }

    private static void placeWater(ServerLevel level, Map.Entry<BlockPos, FluidState> entry, Predicate<BlockPos> mask) {
        BlockPos pos = entry.getKey();
        if (loaded(level, pos) && level.isEmptyBlock(pos) && mask.test(pos)
                && level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING))
            level.setBlockAndUpdate(pos, entry.getValue().createLegacyBlock());
    }

    private static Map<BlockPos, FluidState> waterRefill(ServerLevel level, List<BlockPos> cells, LongSet approved,
                                                         Predicate<BlockPos> mask) {
        if (approved.isEmpty()) return Map.of();
        var seeds = new ArrayList<FluidHead>();
        var seenSeeds = new LongOpenHashSet();
        for (var cell : cells) for (var direction : DIRECTIONS) {
            BlockPos pos = cell.relative(direction);
            if (!seenSeeds.add(pos.asLong()) || !loaded(level, pos)) continue;
            var state = level.getBlockState(pos);
            var fluid = state.getFluidState();
            if (fluid.isSource() && isWater(state)) seeds.add(new FluidHead(pos, fluid));
        }
        if (seeds.isEmpty()) return Map.of();
        seeds.sort(Comparator.comparingInt((FluidHead source) -> source.pos.getY()).reversed());
        var refill = new HashMap<BlockPos, FluidState>();
        var seen = new LongOpenHashSet();
        var queue = new ArrayDeque<BlockPos>();
        for (var seed : seeds) {
            queue.add(seed.pos);
            while (!queue.isEmpty()) {
                BlockPos pos = queue.removeFirst();
                for (var direction : DIRECTIONS) {
                    BlockPos neighbor = pos.relative(direction);
                    if (neighbor.getY() > seed.pos.getY()
                            || seen.contains(neighbor.asLong()) || !loaded(level, neighbor) || !mask.test(neighbor)) continue;
                    var state = level.getBlockState(neighbor);
                    boolean cavity = approved.contains(neighbor.asLong());
                    if (!isWater(state) && (!cavity || state.liquid())) continue;
                    seen.add(neighbor.asLong());
                    if (cavity) refill.put(neighbor, seed.fluid);
                    queue.addLast(neighbor);
                }
            }
        }
        return refill;
    }
}
