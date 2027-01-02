package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

/**
 * Budgeted terrain commit for one {@link BlastShape}.
 *
 * <p>Ground impacts advance through radial bands. Beam interiors with simple palettes can skip
 * the shape test. Drops are aggregated per block
 * state and capped per tick. Water refill and rim decoration run as the final phases.
 */
final class BlastCommit implements StormBlast.Work {
    static final int CELLS_PER_TICK = 8192;
    static final int SECTIONS_PER_TICK = 8;
    static final int WATER_CELLS_PER_TICK = 4096;
    static final int DROP_CAP = 4096;
    private static final int PHASE_CARVE = 0, PHASE_WATER = 1, PHASE_RIM = 2, PHASE_DONE = 3;
    private static final Direction[] DIRECTIONS = Direction.values();

    private static final TicketType<Long> CRATER = TicketType.create("cmi_geode_crater", Long::compare);
    private static long nextTicket;
    private final long ticket;
    private final List<ChunkPos> held;
    private final ServerLevel level;
    private final Explosion context;
    private final BlastShape shape;
    private final BlastSections.Plan plan;
    private final Predicate<BlockPos> mask;
    private final BlockPos directHit;
    private final Long2ObjectOpenHashMap<BlockState> expected;
    private final Consumer<StormBlast.Result> result;
    private final boolean ground;
    private final ArrayList<BlockPos> removed = new ArrayList<>();
    private final ArrayList<BlockPos> openings = new ArrayList<>();
    private final LongOpenHashSet reported = new LongOpenHashSet();
    private final LongOpenHashSet columns = new LongOpenHashSet();
    private final ArrayList<BlastWater.Contact> contacts = new ArrayList<>();
    final DropBuffer drops;
    private final Map<BlockState, Integer> counts = new HashMap<>();
    private final Map<BlockState, BlockPos> samples = new HashMap<>();
    private Consumer<BlockPos> report;
    private BlastWater.Ground water;
    private Iterator<Map.Entry<BlockPos, FluidState>> refill;
    private BlastRim rim;
    boolean decorate = true;
    Vec3 incoming = Vec3.ZERO;
    private int sectionIndex, cellIndex, waterIndex, band;
    private final List<BlockState> rubble = new ArrayList<>();
    private int phase = PHASE_CARVE;
    private int lastCells;

    BlastCommit(ServerLevel level, Explosion context, BlastShape shape, BlastSections.Plan plan,
                Predicate<BlockPos> mask, BlockPos directHit, Long2ObjectOpenHashMap<BlockState> expected,
                Consumer<StormBlast.Result> result) {
        this.level = level;
        this.context = context;
        this.shape = shape;
        this.plan = plan;
        this.mask = pos -> !StormBlast.protectedCell(level, pos) && mask.test(pos);
        this.directHit = directHit;
        this.expected = expected;
        this.result = result;
        this.ground = shape instanceof BlastShape.GroundShape;
        this.drops = new DropBuffer(level);
        // A flight can release its tracking ticket the instant we announce IMPACT. Keep
        // only already-loaded affected columns FULL until the last radial pass completes.
        ticket = ++nextTicket;
        held = radial() ? new ArrayList<>() : List.of();
        if (radial()) {
            var seen = new LongOpenHashSet();
            for (var section : plan.sections) {
                int x = section.key.x(), z = section.key.z();
                if (section.approved.isEmpty() || !seen.add(ChunkPos.asLong(x,z))
                        || level.getChunkSource().getChunkNow(x,z) == null) continue;
                var pos = new ChunkPos(x,z);
                level.getChunkSource().addRegionTicket(CRATER, pos, 0, ticket);
                held.add(pos);
            }
        }
    }

    private void releaseColumns() {
        if (held.isEmpty()) return;
        for (var pos : held) level.getChunkSource().removeRegionTicket(CRATER, pos, 0, ticket);
        held.clear();
    }

    @Override
    public ServerLevel level() {
        return level;
    }

    void reportTo(Consumer<BlockPos> report) {
        this.report = report;
    }

    List<BlockPos> removed() {
        return removed;
    }

    BlastSections.Plan plan() {
        return plan;
    }

    int lastCells() {
        return lastCells;
    }

    boolean done() {
        return phase == PHASE_DONE;
    }

    boolean drain(BooleanSupplier timeLeft) {
        try {
            return advance(timeLeft);
        } catch (RuntimeException | Error failure) {
            releaseColumns();
            throw failure;
        }
    }

    private boolean advance(BooleanSupplier timeLeft) {
        int before = removed.size();
        if (ground && !StormBlast.permitsTerrain(level)) {
            cancel();
            return true;
        }
        if (phase == PHASE_CARVE) {
            if (!carve(timeLeft)) {
                flushCounts();
                lastCells = removed.size() - before;
                return false;
            }
            flushCounts();
            finishCarve();
        }
        if (phase == PHASE_WATER) {
            if (!water(timeLeft)) {
                drops.flush();
                lastCells = removed.size() - before;
                return false;
            }
            phase = PHASE_RIM;
        }
        if (phase == PHASE_RIM && rim != null) {
            if (!rim.tick(timeLeft)) {
                drops.flush();
                lastCells = removed.size() - before;
                return false;
            }
        }
        phase = PHASE_DONE;
        releaseColumns();
        returnRubble();
        drops.flush();
        lastCells = removed.size() - before;
        if (result != null) result.accept(new StormBlast.Result(true, List.copyOf(removed)));
        return true;
    }

    @Override
    public void cancel() {
        phase = PHASE_DONE;
        releaseColumns();
        returnRubble();
        drops.flush();
        if (result != null) result.accept(new StormBlast.Result(false, List.copyOf(removed)));
    }

    /** A failed or vetoed deposit follows the original explosion loot rules exactly once. */
    private void returnRubble() {
        if (rubble.isEmpty()) return;
        BlockPos point = BlockPos.containing(shape.point);
        if (StormBlast.loaded(level, point)) {
            for (var rock : rubble) {
                counts.merge(rock, 1, Integer::sum);
                samples.putIfAbsent(rock, point);
            }
            flushCounts();
        }
        rubble.clear();
    }

    boolean radial() { return plan.bands > 1; }

    private boolean carve(BooleanSupplier timeLeft) {
        int cells = CELLS_PER_TICK;
        int sections = SECTIONS_PER_TICK;
        var list = plan.sections;
        while (sectionIndex < list.size()) {
            var section = list.get(sectionIndex);
            var approved = section.waves[band];
            if (approved != null && !approved.isEmpty()) {
                if (sections-- <= 0) return false;
                if (level.getChunkSource().getChunkNow(section.key.x(), section.key.z()) != null) {
                    boolean fast = !ground && section.kind == BlastShape.SECTION_FULL && simplePalette(section);
                    for (int bit = approved.nextSetBit(cellIndex); bit >= 0; bit = approved.nextSetBit(cellIndex)) {
                        if (cells-- <= 0 || !timeLeft.getAsBoolean()
                                || timeLeft instanceof StormBlast.TickBudget shared && !shared.takeCell()) return false;
                        cellIndex = bit + 1;
                        carve(section, bit, fast);
                    }
                }
            }
            sectionIndex++;
            cellIndex = 0;
        }
        sectionIndex = 0;
        return ++band == plan.bands;
    }

    private void carve(BlastSections.Section section, int bit, boolean fast) {
        long key = section.cell(bit);
        BlockPos pos = BlockPos.of(key);
        boolean direct = directHit != null && key == directHit.asLong();
        if (!StormBlast.loaded(level, pos) || !mask.test(pos)) return;
        var state = level.getBlockState(pos);
        if (expected != null && expected.get(key) != state) return;
        if (state.isAir() || state.liquid()) return;
        if (direct) {
            if (state.getDestroySpeed(level, pos) < 0) return;
        } else {
            float resistance = state.getExplosionResistance(level, pos, context);
            if (resistance >= BlastShape.RESISTANCE_CUTOFF || state.getDestroySpeed(level, pos) < 0) return;
            if (!fast && !shape.contains(pos, resistance)) return;
        }
        if (simple(state)) {
            if (!level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2)) return;
            // Withhold a small fraction of excavated rock for the ejecta apron.
            if (ground && !((BlastShape.GroundShape) shape).wet && rubble.size() < 512
                    && state.getFluidState().isEmpty()
                    && (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
                        || state.is(Blocks.GRAVEL) || state.is(Blocks.TUFF))
                    && (it.unimi.dsi.fastutil.HashCommon.murmurHash3(key ^ shape.seed) & 31) == 0)
                rubble.add(state);
            else {
                counts.merge(state, 1, Integer::sum);
                samples.putIfAbsent(state, pos.immutable());
            }
            report(pos);
        } else {
            state.onExplosionHit(level, pos, context, drops::accept);
            if (level.isEmptyBlock(pos)) report(pos);
            for (var direction : DIRECTIONS) {
                BlockPos neighbor = pos.relative(direction);
                if (StormBlast.loaded(level, neighbor) && level.isEmptyBlock(neighbor)) report(neighbor);
            }
        }
        if (ground && decorate && pos.distToCenterSqr(shape.point) > .37 * shape.radius * shape.radius
                && level.isEmptyBlock(pos)) openings.add(pos.immutable());
        if (ground && level.isEmptyBlock(pos)) {
            long column = BlastWater.column(pos.getX(), pos.getZ());
            columns.add(column);
            scanWater(pos, column);
        }
    }

    private void scanWater(BlockPos pos, long column) {
        for (var direction : DIRECTIONS) {
            BlockPos neighbor = pos.relative(direction);
            if (!StormBlast.loaded(level, neighbor)) continue;
            var state = level.getBlockState(neighbor);
            if (BlastWater.isWater(state) && state.getFluidState().isSource())
                contacts.add(new BlastWater.Contact(column, neighbor.getY()));
        }
    }

    private void report(BlockPos pos) {
        var immutable = pos.immutable();
        if (!reported.add(immutable.asLong())) return;
        removed.add(immutable);
        if (report != null) report.accept(immutable);
    }

    private boolean simplePalette(BlastSections.Section section) {
        if (!section.paletteChecked) {
            var chunk = level.getChunk(section.key.x(), section.key.z());
            var data = chunk.getSection(level.getSectionIndexFromSectionY(section.key.y()));
            section.simplePalette = !data.maybeHas(state ->
                    state.liquid() || state.hasBlockEntity() || !(state.isAir() || simple(state)));
            section.paletteChecked = true;
        }
        return section.simplePalette;
    }

    private void flushCounts() {
        aggregateDrops(level, context, drops, counts, samples);
        counts.clear();
        samples.clear();
        drops.flush();
    }

    private void finishCarve() {
        if (ground) {
            water = BlastWater.prepare(columns, contacts);
            phase = water.isEmpty() ? PHASE_RIM : PHASE_WATER;
            rim = new BlastRim(level, (BlastShape.GroundShape) shape, mask, plan, openings, decorate, rubble, incoming);
        } else {
            refill = BlastWater.breadthFirst(level, removed, reported, mask).entrySet().iterator();
            phase = PHASE_WATER;
        }
    }

    private boolean water(BooleanSupplier timeLeft) {
        if (ground) {
            if (water == null || water.isEmpty()) return true;
            waterIndex = water.fill(level, removed, waterIndex, mask, timeLeft);
            return waterIndex >= removed.size();
        }
        int placed = 0;
        while (refill.hasNext() && placed++ < WATER_CELLS_PER_TICK && timeLeft.getAsBoolean())
            BlastWater.place(level, refill.next(), mask);
        return !refill.hasNext();
    }

    // ---------------------------------------------------------------------------------------
    // Shared drops
    // ---------------------------------------------------------------------------------------

    static boolean craterGround(BlockState state) {
        return state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.BASE_STONE_NETHER)
                || state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA)
                || state.is(Blocks.GRAVEL) || state.is(Blocks.SANDSTONE) || state.is(Blocks.RED_SANDSTONE)
                || state.is(Blocks.END_STONE);
    }

    static boolean simple(BlockState state) {
        return !state.hasBlockEntity() && !state.isAir() && !state.liquid()
                && (craterGround(state) || state.is(BlockTags.LEAVES) || state.is(Blocks.TUFF)
                    || state.is(Blocks.CALCITE) || state.is(Blocks.BASALT) || state.is(Blocks.SMOOTH_BASALT)
                    || state.is(Blocks.DEEPSLATE) || state.is(Blocks.BLACKSTONE));
    }

    private static void aggregateDrops(ServerLevel level, Explosion context, DropBuffer drops,
                                       Map<BlockState, Integer> counts, Map<BlockState, BlockPos> samples) {
        for (var entry : counts.entrySet()) {
            BlockPos sample = samples.get(entry.getKey());
            if (sample == null) continue;
            int count = entry.getValue();
            int rolls = rolls(count);
            int each = count / rolls, remainder = count % rolls;
            for (int roll = 0; roll < rolls; roll++) {
                int multiplier = each + (roll == 0 ? remainder : 0);
                if (multiplier <= 0) continue;
                for (ItemStack template : lootDrops(entry.getKey(), level, sample, context)) {
                    int remaining = Math.min(template.getCount() * multiplier, DROP_CAP);
                    while (remaining > 0) {
                        int size = Math.min(remaining, template.getMaxStackSize());
                        var stack = template.copy();
                        stack.setCount(size);
                        drops.accept(stack, sample);
                        remaining -= size;
                    }
                }
            }
        }
    }

    /** Body drops: one loot roll per state (or the configured sample count), spread over the body cells. */
    static void spawnBodyDrops(ServerLevel level, Explosion context, List<BlockPos> positions,
                               Map<BlockState, Integer> counts, Map<BlockState, BlockPos> samples) {
        if (positions.isEmpty()) return;
        var drops = new DropBuffer(level);
        int used = 0;
        for (var entry : counts.entrySet()) {
            BlockPos sample = samples.get(entry.getKey());
            if (sample == null) continue;
            int count = entry.getValue();
            int rolls = rolls(count);
            int each = count / rolls, remainder = count % rolls;
            for (int roll = 0; roll < rolls; roll++) {
                int multiplier = each + (roll == 0 ? remainder : 0);
                if (multiplier <= 0) continue;
                for (ItemStack template : lootDrops(entry.getKey(), level, sample, context)) {
                    int remaining = Math.min(template.getCount() * multiplier, DROP_CAP);
                    while (remaining > 0) {
                        int size = Math.min(remaining, template.getMaxStackSize());
                        var stack = template.copy();
                        stack.setCount(size);
                        int index = (int) Math.min(positions.size() - 1,
                                (long) used * positions.size() / DropBuffer.MAX_ENTRIES);
                        drops.accept(stack, positions.get(index));
                        used++;
                        remaining -= size;
                    }
                }
            }
        }
        drops.flush();
    }

    private static int rolls(int count) {
        return Math.min(Math.max(1, ServerConfig.stormBlastDropSamples), Math.max(1, count));
    }

    private static List<ItemStack> lootDrops(BlockState state, ServerLevel level, BlockPos pos, Explosion context) {
        var builder = new LootParams.Builder(level)
                .withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(pos))
                .withParameter(LootContextParams.TOOL, ItemStack.EMPTY)
                .withOptionalParameter(LootContextParams.BLOCK_ENTITY,
                        state.hasBlockEntity() ? level.getBlockEntity(pos) : null)
                .withOptionalParameter(LootContextParams.THIS_ENTITY, context.getDirectSourceEntity());
        if (context.getBlockInteraction() == Explosion.BlockInteraction.DESTROY_WITH_DECAY)
            builder.withParameter(LootContextParams.EXPLOSION_RADIUS, context.radius());
        return state.getDrops(builder);
    }

    static final class DropBuffer {
        static final int MAX_ENTRIES = 256;
        private final ServerLevel level;
        private final Map<Item, Entry> merged = new HashMap<>();
        private final ArrayList<Entry> extra = new ArrayList<>();

        DropBuffer(ServerLevel level) {
            this.level = level;
        }

        void accept(ItemStack stack, BlockPos at) {
            if (stack.isEmpty()) return;
            var entry = merged.get(stack.getItem());
            int max = Math.min(64, stack.getMaxStackSize());
            if (entry != null && ItemStack.isSameItemSameComponents(entry.stack, stack)) {
                int moved = Math.min(max - entry.stack.getCount(), stack.getCount());
                if (moved > 0) {
                    entry.stack.grow(moved);
                    stack.shrink(moved);
                }
                if (stack.isEmpty()) return;
            }
            if (merged.size() + extra.size() >= MAX_ENTRIES) return;
            if (entry == null) merged.put(stack.getItem(), new Entry(at.immutable(), stack.copy()));
            else extra.add(new Entry(at.immutable(), stack.copy()));
        }

        StormDrillLoot drill;

        private void drop(Entry entry) {
            if (entry.stack.isEmpty()) return;
            if (drill != null) drill.offer(entry.pos,entry.stack);
            if (!entry.stack.isEmpty()) Block.popResource(level,entry.pos,entry.stack);
        }

        void flush() {
            for (Entry entry : merged.values()) drop(entry);
            for (Entry entry : extra) drop(entry);
            merged.clear();
            extra.clear();
        }

        private record Entry(BlockPos pos, ItemStack stack) {}
    }
}
