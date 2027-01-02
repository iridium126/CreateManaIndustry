package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.rift.RiftWorldAccess;
import com.iridium126.createmanaindustry.content.allaystorm.rift.sable.RiftSableFreeze;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.platform.SableAssemblyPlatform;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickContainerAccess;

/** Incremental, reversible variant of Sable's assembly path. A frozen plot owns
 * the moved prefix, the world owns the suffix. Never replay template contents. */
final class TrialAssembly {
    static final String MOVING = "Moving";
    private static final TicketType<UUID> RETURN = TicketType.create("cmi_trial_return", UUID::compareTo);
    final StormSableBodies.Body body;
    private final ServerLevel level;
    private final BlockPos anchor, offset;
    private final long[] journal;
    private final StormImpactGuard guard;
    private final Set<ChunkPos> tickets = new HashSet<>();
    private int moved;
    private boolean closed;

    static TrialAssembly begin(ServerLevel level, BlockPos anchor, LongSet cargo) {
        var container = SubLevelContainer.getContainer(level);
        if (container == null || container.getOccupancy().nextClearBit(0) >= 1 << (2 * container.getLogSideLength()))
            throw new IllegalStateException("No free Sable plot");
        var pose = new Pose3d();
        pose.position().set(anchor.getX() + .5, anchor.getY() + .5, anchor.getZ() + .5);
        var sub = (ServerSubLevel) container.allocateNewSubLevel(pose);
        var body = StormSableBodies.wrap(level, sub);
        try {
            var plot = sub.getPlot();
            plot.newEmptyChunk(plot.getCenterChunk());
            var pivot = plot.getCenterBlock();
            sub.logicalPose().rotationPoint().set(pivot.getX() + .5, pivot.getY() + .5, pivot.getZ() + .5);
            var tag = new CompoundTag();
            tag.putLong("Origin", anchor.asLong());
            tag.putInt("Round", StormBodyFlight.Round.CHAMBER.ordinal());
            tag.putLongArray(MOVING, new long[cargo.size()]);
            body.persist(tag);
            body.retain(true);
            return new TrialAssembly(body, cargo);
        } catch (RuntimeException failure) {
            RiftSableFreeze.unlock(sub, false);
            body.remove();
            throw failure;
        }
    }

    TrialAssembly(StormSableBodies.Body body, LongSet cargo) {
        this.body = body;
        level = body.level;
        var tag = body.data();
        anchor = BlockPos.of(tag.getLong("Origin"));
        offset = body.plotAnchor().subtract(anchor);
        journal = tag.getLongArray(MOVING);
        moved = tag.getInt("Moved");
        if (moved < 0 || moved > journal.length) throw new IllegalStateException("Invalid trial move journal");
        RiftSableFreeze.lock(body.subLevel());
        body.assembling = true;
        guard = new StormImpactGuard(level, pos -> (cargo != null && cargo.contains(pos.asLong())) || body.owns(pos));
    }

    boolean advance(List<BlockPos> blocks, TrialLayout layout) {
        if (closed || body.removed() || blocks.size() != journal.length) throw new IllegalStateException("Lost trial plot");
        long deadline = System.nanoTime() + 2_500_000;
        int limit = Math.min(blocks.size(), moved + 1024);
        try (var ignored = RiftWorldAccess.open()) {
            while (moved < limit) {
                var pos = blocks.get(moved);
                var destination = pos.offset(offset);
                var plot = body.subLevel().getPlot();
                var key = new ChunkPos(destination);
                if (!plot.contains(key) || level.isOutsideBuildHeight(destination))
                    throw new IllegalStateException("Chamber exceeds Sable plot");
                if (plot.getChunkHolder(plot.toLocal(key)) == null) plot.newEmptyChunk(key);
                var src = loaded(pos);
                var expected = layout.cells.get(pos.asLong());
                if (src == null || expected == null || !level.getWorldBorder().isWithinBounds(pos)
                        || !expected.matches(src.getBlockState(pos)))
                    throw new IllegalStateException("Trial cargo changed at " + pos);
                var dst = plot.getChunkHolder(plot.toLocal(key)).getChunk();
                move(src, pos, dst, destination);
                journal[moved++] = pos.asLong();
                if ((moved & 15) == 0 && System.nanoTime() >= deadline) break;
            }
        } finally {
            body.data().putInt("Moved", moved);
        }
        if (moved != blocks.size()) return false;
        var sub = body.subLevel();
        sub.updateMergedMassData(1);
        var mass = sub.getMassTracker();
        var com = mass.getCenterOfMass();
        if (com == null || !(mass.getMass() > 0)) throw new IllegalStateException("Missing chamber mass");
        var pipeline = SubLevelContainer.getContainer(level).physicsSystem().getPipeline();
        RiftSableFreeze.unlock(sub, false);
        sub.logicalPose().rotationPoint().set(com);
        sub.logicalPose().position().set(com).sub(offset.getX(), offset.getY(), offset.getZ());
        pipeline.teleport(sub, sub.logicalPose().position(), sub.logicalPose().orientation());
        pipeline.resetVelocity(sub);
        sub.updateLastPose();
        body.data().remove(MOVING);
        body.data().remove("Moved");
        close();
        return true;
    }

    private LevelChunk loaded(BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
    }

    // Restart and cancellation always undo the prefix, even if the storm no longer exists.
    boolean rollback() {
        if (closed || body.removed()) { close(); return true; }
        long deadline = System.nanoTime() + 2_500_000;
        int stop = Math.max(0, moved - 1024);
        try (var ignored = RiftWorldAccess.open()) {
            while (moved > stop) {
                var pos = BlockPos.of(journal[moved - 1]);
                var chunk = new ChunkPos(pos);
                if (tickets.add(chunk)) level.getChunkSource().addRegionTicket(RETURN, chunk, 0, body.id());
                var dst = loaded(pos);
                if (dst == null) return false;
                var plot = body.subLevel().getPlot();
                var from = pos.offset(offset);
                var holder = plot.getChunkHolder(plot.toLocal(new ChunkPos(from)));
                if (holder == null) throw new IllegalStateException("Missing plot chunk for " + pos);
                var src = holder.getChunk();
                if (!src.getBlockState(from).isAir()) {
                    if (!dst.getBlockState(pos).isAir()) {
                        releaseTickets();
                        throw new IllegalStateException("Occupied trial rollback destination " + pos);
                    }
                    move(src, from, dst, pos);
                }
                moved--;
                if ((moved & 15) == 0 && System.nanoTime() >= deadline) break;
            }
        } finally {
            body.data().putInt("Moved", moved);
        }
        if (moved != 0) return false;
        close();
        body.remove();
        return true;
    }

    void close() {
        if (closed) return;
        closed = true;
        body.assembling = false;
        guard.close();
        RiftSableFreeze.unlock(body.subLevel(), false);
        releaseTickets();
    }

    private void releaseTickets() {
        for (var chunk : tickets) level.getChunkSource().removeRegionTicket(RETURN, chunk, 0, body.id());
        tickets.clear();
    }

    private void move(LevelChunk src, BlockPos from, LevelChunk dst, BlockPos to) {
        BlockState state = src.getBlockState(from);
        if (state.isAir() || !dst.getBlockState(to).isAir()) throw new IllegalStateException("Unsafe trial move");
        // The level's last-chunk cache can still reference a removed plot during
        // the tick in which Sable reloads that plot. Use the actual chunk holders.
        var entity = state.hasBlockEntity() ? src.getBlockEntity(from) : null;
        if (entity == null && state.hasBlockEntity()) throw new IllegalStateException("Missing block entity at " + from);
        var nbt = entity == null ? null : entity.saveWithFullMetadata(level.registryAccess());
        boolean capture = level.captureBlockSnapshots;
        SableAssemblyPlatform.INSTANCE.setIgnoreOnPlace(level, true);
        try {
            // Suppress placement logic and neighbour cascades across a partial redstone circuit.
            write(dst, to, state, nbt);
            if (entity != null) src.removeBlockEntity(from);
            write(src, from, Blocks.AIR.defaultBlockState(), null);
            transfer(src.getBlockTicks(), dst.getBlockTicks(), from, to, state.getBlock());
            if (!state.getFluidState().isEmpty())
                transfer(src.getFluidTicks(), dst.getFluidTicks(), from, to, state.getFluidState().getType());
        } catch (RuntimeException failure) {
            if (!dst.getBlockState(to).isAir()) {
                if (entity != null) dst.removeBlockEntity(to);
                write(dst, to, Blocks.AIR.defaultBlockState(), null);
            }
            if (src.getBlockState(from).isAir()) write(src, from, state, nbt);
            else if (entity != null) load(src, from, nbt);
            throw failure;
        } finally {
            guard.removing = null;
            SableAssemblyPlatform.INSTANCE.setIgnoreOnPlace(level, capture);
        }
    }

    private void write(LevelChunk chunk, BlockPos pos, BlockState state, CompoundTag nbt) {
        guard.removing = pos;
        var old = chunk.setBlockState(pos, state, true);
        if (old == null || chunk.getBlockState(pos) != state) throw new IllegalStateException("Rejected move at " + pos);
        if (nbt != null) load(chunk, pos, nbt);
        level.onBlockStateChange(pos, old, state);
        level.sendBlockUpdated(pos, old, state, 2);
    }

    private void load(LevelChunk chunk, BlockPos pos, CompoundTag nbt) {
        nbt.putInt("x", pos.getX());
        nbt.putInt("y", pos.getY());
        nbt.putInt("z", pos.getZ());
        var entity = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE);
        if (entity == null) throw new IllegalStateException("Missing destination entity at " + pos);
        entity.loadWithComponents(nbt, level.registryAccess());
        entity.setChanged();
    }

    private static <T> void transfer(TickContainerAccess<T> src, TickContainerAccess<T> dst,
                                     BlockPos from, BlockPos to, T type) {
        if (!(src instanceof LevelChunkTicks<T> ticks) || !ticks.hasScheduledTick(from, type)) return;
        ticks.removeIf(tick -> {
            if (!from.equals(tick.pos())) return false;
            dst.schedule(new ScheduledTick<>(tick.type(), to, tick.triggerTick(), tick.priority(), tick.subTickOrder()));
            return true;
        });
    }
}
