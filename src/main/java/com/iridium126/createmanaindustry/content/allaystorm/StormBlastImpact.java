package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import com.iridium126.createmanaindustry.infrastructure.advancement.CMIAdvancementTriggers;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;

/**
 * Impact-tick pipeline for geode blasts.
 *
 * <p>Body cleanup is budgeted (4096 cells and 4 ms); when it overruns, only the
 * remaining block removal and {@code finishBody} are deferred, while drops, damage, knockback and
 * the IMPACT announcement still run on the impact tick. Terrain is handed to {@link BlastCommit}.
 */
final class StormBlastImpact {
    static int bodyCells = 4096;
    static long bodyNanos = 4_000_000L;

    private StormBlastImpact() {}

    static BlastCommit run(ServerLevel level, Vec3 point, GeodeImpactProfile profile, Predicate<BlockPos> mask,
                           StormBlast.BodyPlan body, Consumer<StormBlast.Result> result) {
        float power = profile.power();
        boolean terrain = StormBlast.permitsTerrain(level);
        var context = StormBlast.createExplosion(level, point, power, terrain);
        if (EventHooks.onExplosionStart(level, context)) {
            result.accept(new StormBlast.Result(false, List.of()));
            return null;
        }
        level.gameEvent(null, GameEvent.EXPLODE, point);

        var bodyKeys = new LongOpenHashSet();
        if (terrain) for (BlockPos pos : body.blocks()) {
            if (!StormBlast.loaded(level, pos)) continue;
            var immutable = pos.immutable();
            if (bodyKeys.add(immutable.asLong())) context.getToBlow().add(immutable);
        }

        BlastShape shape = terrain ? BlastShape.ground(point, profile, body.seed()) : null;
        BlastSections.Plan plan = terrain ? BlastSections.plan(level, shape) : null;
        if (plan != null) plan.forEach(pos -> {
            if (!bodyKeys.contains(pos.asLong()) && !StormBlast.protectedCell(level, pos) && mask.test(pos))
                context.getToBlow().add(pos);
        });

        var entities = StormBlast.entities(level, context, point, power);
        var approvedBody = new ArrayList<BlockPos>();
        if (plan != null) for (var pos : context.getToBlow()) {
            long key = pos.asLong();
            if (bodyKeys.remove(key)) approvedBody.add(pos.immutable());
            else plan.approve(pos);
        }
        context.getToBlow().clear();

        var bodyWork = new BodyWork(level, context, approvedBody, body.plot());
        try {
            bodyWork.plan();
            if (body.ejecta() != null) bodyWork.select(body.ejecta());
            bodyWork.clear(bodyCells, bodyNanos);
            bodyWork.spawnDrops();
        } catch (RuntimeException | Error failure) {
            bodyWork.guard.close();
            throw failure;
        }
        if (bodyWork.done()) bodyWork.finish(body.finishBody());
        else StormBlast.enqueue(level, new BodyJob(bodyWork, body.finishBody()));

        StormBlast.affectEntities(level, context, point, power, entities,
                player -> CMIAdvancementTriggers.STORM_GEODE_KILL.get().trigger(player));
        body.announce().run();

        BlastCommit commit = null;
        if (terrain && plan.approved() > 0) {
            commit = new BlastCommit(level, context, shape, plan, mask, null, null, null);
            commit.decorate = body.decorate();
            if (body.ejecta() != null) commit.incoming = body.ejecta().incoming().normalize();
            StormBlast.enqueue(level, commit);
        }
        result.accept(new StormBlast.Result(true, List.of()));
        return commit;
    }

    static final class BodyWork {
        private final ServerLevel level;
        private final Explosion context;
        private final List<BlockPos> approved;
        private final ArrayList<BlockPos> clear = new ArrayList<>();
        private final ArrayList<BlockPos> special = new ArrayList<>();
        private final Map<BlockState, Integer> counts = new HashMap<>();
        private final Map<BlockState, BlockPos> samples = new HashMap<>();
        private final BlastCommit.DropBuffer drops;
        private int clearIndex, specialIndex;

        private final StormImpactGuard guard;
        private final boolean plot;
        private GeodeEjecta.Launch[] launches;
        private java.util.UUID body;
        private boolean wet;

        void select(GeodeEjecta ejecta) {
            launches = ejecta.select(level, clear, bodyCells);
            body = ejecta.body();
            wet = ejecta.profile().wet();
        }

        BodyWork(ServerLevel level, Explosion context, List<BlockPos> approved, Predicate<BlockPos> owns) {
            guard = new StormImpactGuard(level,owns);
            plot = owns != null;
            this.level = level;
            this.context = context;
            this.approved = approved;
            this.drops = new BlastCommit.DropBuffer(level);
        }

        void plan() {
            for (var pos : approved) {
                if (!StormBlast.loaded(level, pos)) continue;
                var state = level.getBlockState(pos);
                if (state.isAir()) continue;
                if (state.liquid()) {
                    if (plot) clear.add(pos);
                    continue;
                }
                if (!plot && (state.getExplosionResistance(level,pos,context) >= BlastShape.RESISTANCE_CUTOFF
                        || state.getDestroySpeed(level,pos) < 0)) continue;
                if (fastBody(state)) {
                    clear.add(pos);
                    counts.merge(state, 1, Integer::sum);
                    samples.putIfAbsent(state, pos);
                } else {
                    special.add(pos);
                }
            }
        }

        void clear(int cells, long nanos) {
            long started = System.nanoTime();
            int budget = cells;
            int stride = StormBlast.CLOCK_STRIDE;
            while (clearIndex < clear.size() && budget-- > 0) {
                BlockPos pos = clear.get(clearIndex++);
                guard.removing = pos;
                boolean removed = level.setBlock(pos, Blocks.AIR.defaultBlockState(), plot ? 2 | 16 | 32 : 2);
                guard.removing = null;
                if (removed && launches != null && clearIndex <= launches.length) {
                    var launch = launches[clearIndex - 1];
                    if (launch != null && launch.cell().equals(pos)
                            && GeodeFragmentEntity.launch(level, body, launch, wet)) {
                        counts.computeIfPresent(launch.state(), (state, total) -> total > 1 ? total - 1 : null);
                    }
                }
                if (!plot) StormBlast.pending(level, pos);
                if (--stride <= 0) {
                    stride = StormBlast.CLOCK_STRIDE;
                    if (System.nanoTime() - started >= nanos) break;
                }
            }
            stride = StormBlast.CLOCK_STRIDE;
            while (specialIndex < special.size() && budget-- > 0) {
                BlockPos pos = special.get(specialIndex++);
                var state = level.getBlockState(pos);
                if (state.isAir()) continue;
                guard.removing = pos;
                state.onExplosionHit(level, pos, context, drops::accept);
                if (plot && !level.isEmptyBlock(pos))
                    level.setBlock(pos,Blocks.AIR.defaultBlockState(),2 | 16 | 32);
                guard.removing = null;
                if (!plot && level.isEmptyBlock(pos)) StormBlast.pending(level, pos);
                if (!plot) for (var direction : Direction.values()) {
                    BlockPos neighbor = pos.relative(direction);
                    if (StormBlast.loaded(level, neighbor) && level.isEmptyBlock(neighbor))
                        StormBlast.pending(level, neighbor);
                }
                if (--stride <= 0) {
                    stride = StormBlast.CLOCK_STRIDE;
                    if (System.nanoTime() - started >= nanos) break;
                }
            }
            drops.flush();
        }

        void spawnDrops() {
            // Deferred cells have already been accounted for in this loot roll.
            launches = null;
            BlastCommit.spawnBodyDrops(level, context, approved, counts, samples);
        }

        boolean done() {
            return clearIndex >= clear.size() && specialIndex >= special.size();
        }

        void finish(Runnable callback) {
            guard.close();
            callback.run();
        }

        void force() {
            clear(Integer.MAX_VALUE, Long.MAX_VALUE);
        }

        private static boolean fastBody(BlockState state) {
            return !state.hasBlockEntity()
                    && (StormGeodeSeed.material(state) != 0 || StormGeodeSeed.crystal(state));
        }
    }

    static final class BodyJob implements StormBlast.Work {
        private final BodyWork work;
        private final Runnable finishBody;

        BodyJob(BodyWork work, Runnable finishBody) {
            this.work = work;
            this.finishBody = finishBody;
        }

        @Override
        public ServerLevel level() {
            return work.level;
        }

        boolean drain(BooleanSupplier timeLeft) {
            try {
                work.clear(bodyCells, bodyNanos);
            } catch (RuntimeException | Error failure) {
                work.guard.close();
                throw failure;
            }
            if (!work.done()) return false;
            work.finish(finishBody);
            return true;
        }

        @Override
        public void cancel() {
            try { work.force(); }
            finally { work.guard.close(); }
            finishBody.run();
        }
    }
}
