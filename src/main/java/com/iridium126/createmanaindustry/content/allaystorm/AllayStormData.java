package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.rift.RiftRules;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.neoforged.neoforge.attachment.IAttachmentHolder;
import net.neoforged.neoforge.attachment.IAttachmentSerializer;

import java.util.BitSet;

/**
 * Server-authoritative Allay Storm state, attached to each {@code ServerLevel}
 * (one storm per dimension — the client engine is single-storm by design).
 * <p>
 * The storm is a BOSS made of up to {@link #MAX_COUNT} GPU particles: the
 * server owns only what must be durable and consistent — the definition
 * (anchor/count/seed), the FROZEN GROWTH LAW (the vortex phase invariants),
 * the member DEATH set (alive-member consistency across clients and
 * restarts) and a sparse HP table for damaged-but-alive members. Member
 * POSITIONS never live here: they are client-side GPU state, deterministically
 * re-derived from {@code seed = hash(stormSeed, memberIdx)} plus the shared
 * game clock. Neither the vortex RADIUS nor its ANGULAR VELOCITY is state:
 * clients derive the radius from the synced population every frame
 * ({@link #vortexRadius}) and ω follows ({@link #vortexOmega}).
 * <p>
 * The sparse HP
 * map holds only damaged-alive members (everything else is the 20 HP vanilla
 * Allay maximum); dead members are the {@link #dead} bit set and never re-enter
 * the HP map. Vanilla regen (2 HP/s) runs in {@link AllayStormManager}.
 */
public final class AllayStormData {

    /** Stress-test ceiling (2^17); mirrors AllayStormSpec.MAX_COUNT. */
    public static final int MAX_COUNT = 131072;
    /** Vanilla Allay MAX_HEALTH. */
    public static final float MAX_HP = 20.0f;
    /** stormSeed is quantized to 24 bits so it survives a float round-trip in GLSL. */
    public static final int SEED_MASK = (1 << 24) - 1;

    /**
     * Radius anchor: the default summon population, pinned to
     * {@link #RADIUS_AT_ANCHOR}. The curve is a single quadratic in the
     * radius, never a piecewise interpolation; see {@link #vortexRadius}.
     */
    public static final int RADIUS_ANCHOR_COUNT = 1024;
    /** Radius at {@link #RADIUS_ANCHOR_COUNT}. */
    public static final float RADIUS_AT_ANCHOR = 4f;
    /** Population whose radius is pinned to {@link #RADIUS_AT_FULL_COUNT}. */
    public static final int FULL_RADIUS_COUNT = 65536;
    /** Radius at {@link #FULL_RADIUS_COUNT}: 1.5 times the historical 32. */
    public static final float RADIUS_AT_FULL_COUNT = 48f;
    /** Defensive ceiling; the hard population ceiling stays below it. */
    public static final float RADIUS_MAX = 128f;
    /**
     * Linear radial member density (members per block of radius) at the
     * anchor: {@code count / R}. The radius law is chosen so this quantity
     * changes linearly with R: {@code count = A·R + B·R²}.
     */
    public static final double RADIUS_DENSITY_ANCHOR =
            RADIUS_ANCHOR_COUNT / (double) RADIUS_AT_ANCHOR;
    /** Linear radial density at {@link #FULL_RADIUS_COUNT}. */
    public static final double RADIUS_DENSITY_FULL =
            FULL_RADIUS_COUNT / (double) RADIUS_AT_FULL_COUNT;
    /** B in {@code count = A·R + B·R²}; the slope of the linear density. */
    public static final double RADIUS_DENSITY_SLOPE =
            (RADIUS_DENSITY_FULL - RADIUS_DENSITY_ANCHOR)
                    / (RADIUS_AT_FULL_COUNT - RADIUS_AT_ANCHOR);
    /** A in {@code count = A·R + B·R²}; members per block at R→0. */
    public static final double RADIUS_COUNT_PER_BLOCK =
            RADIUS_DENSITY_ANCHOR - RADIUS_DENSITY_SLOPE * RADIUS_AT_ANCHOR;

    // (the fixed storm altitude moved to ServerConfig.stormChaseY — it rides
    // the center packet's Y every snapshot, so it stays live-read, never a
    // frozen per-storm constant)

    public boolean active;
    public BlockPos anchor = BlockPos.ZERO;
    /**
     * GENERATED member population (alive + dead): starts at the command's
     * initial count and GROWS on the server tick toward {@link #finalCount}
     * ({@link AllayStormManager} growth clock — kills never slow it, dead
     * indices never regenerate). New indices become members as this advances;
     * persisted, so growth survives restarts. The storm radius derives from
     * it on every client ({@link #vortexRadius}) — the radius itself is
     * never stored here.
     */
    public int count;
    /** 24-bit instance seed; member i's seed = hash(stormSeed, i) on every client. */
    public int stormSeed;

    // ---- frozen growth law (the vortex phase invariants) -------------------
    /**
     * The typhoon's phase functions are INTEGRALS of rates that depend on the
     * radius. A naive {@code rate(R) * timeSec} re-derives the whole pattern
     * phase whenever R moves — amplified by the accumulated world clock into
     * target teleports (the "storm clumps into a blob" bug). The fix: the
     * growth law {@code count(t) = count0 + g*t} plus the quadratic radius
     * law makes those integrals CLOSED FORM in {@code R} and {@code ln R} —
     * every client evaluates the identical bounded expression from the synced
     * constants below, frozen at creation. Mid-flight config changes never
     * retcon a living storm's phase law (same generation discipline as the
     * seed).
     */
    /** Radius at creation ({@link #vortexRadius}); the phase integral's R₀. */
    public float creationRadius;
    /** Radius at full growth ({@link #vortexRadius}); the growth window's end. */
    public float finalRadius;
    /** Generated-population ceiling this storm grows toward (frozen config). */
    public int finalCount;
    /** Frozen growth rate (members/s); 0 = this storm never grows. */
    public double growthPerSecond;
    /** Creation gameTime; part of the persistent storm identity, not reset by phase recovery. */
    public long createdAtGameTime;
    /** Only set when recovering the phase law; otherwise the phase starts at creation. */
    long phaseStartOverride = -1;
    /** -1 while unopened; otherwise the first-open server tick. */
    public long riftOpenedAt = -1;

    public long phaseStartGameTime() {
        return phaseStartOverride >= 0 ? phaseStartOverride : createdAtGameTime;
    }

    /** Dead members; alive population = count - cardinality. */
    public final BitSet dead = new BitSet();
    final StormWarehouse.Hands hands = new StormWarehouse.Hands();
    /** Occupied by a sealed item. The unavailable bitmap also contains these indices. */
    final BitSet paused = new BitSet();
    /** Saved vanilla state of members touched by a spell. */
    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<CompoundTag> spellState =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<java.util.UUID> originalAllays =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    /** HP of damaged-but-alive members; absent = full HP. */
    public final Int2FloatOpenHashMap hp = new Int2FloatOpenHashMap();
    {
        // absent keys read as full HP (the map's own default is 0f, which
        // would kill every healthy member on its first hit report)
        hp.defaultReturnValue(MAX_HP);
    }

    /** Alive member count under the current definition. */
    public int aliveCount() {
        return Math.max(0, count - dead.cardinality());
    }

    boolean readyToDisperse() {
        return active && count > 0 && count == finalCount && aliveCount() * 1000L < finalCount;
    }

    /** HP lookup with the full-HP default. */
    public float hpOf(int memberIdx) {
        return hp.get(memberIdx);
    }

    /**
     * Freezes the growth law (rate/ceiling/creation time — the vortex phase
     * invariants) at creation. The radius derives from the population
     * ({@link #vortexRadius}) and the spin rate follows client-side
     * ({@link #vortexOmega}); handedness comes from the seed's low bit so it
     * survives restarts with zero extra state.
     */
    public static AllayStormData create(BlockPos anchor, int count,
            long createdAtGameTime, int seed) {
        AllayStormData d = new AllayStormData();
        d.active = true;
        d.anchor = anchor.atY(ServerConfig.stormChaseY);
        d.count = Math.max(1, Math.min(MAX_COUNT, count));
        d.stormSeed = seed & SEED_MASK;
        d.createdAtGameTime = createdAtGameTime;
        if (d.count >= RiftRules.OPEN_COUNT) d.riftOpenedAt = createdAtGameTime;
        d.growthPerSecond = boundedGrowthRate(ServerConfig.stormGrowthPerSecond);
        d.finalCount = (int) Math.min(MAX_COUNT, Math.max(d.count, ServerConfig.stormMaxCount));
        d.creationRadius = vortexRadius(d.count);
        // a zero rate means the storm never grows: the growth window is
        // empty and the final radius IS the creation radius
        d.finalRadius = d.growthPerSecond > 0.0 ? vortexRadius(d.finalCount) : d.creationRadius;
        return d;
    }

    /**
     * Storm radius. The population/radius relation is the single quadratic
     * {@code count = A·R + B·R²} (see {@link #RADIUS_COUNT_PER_BLOCK} and
     * {@link #RADIUS_DENSITY_SLOPE}); inverting it needs only a square root:
     * <pre>
     *   R = (-A + sqrt(A² + 4·B·count)) / (2·B)
     * </pre>
     * This pins the 1024-member storm to 4 and the 65536-member storm to 48,
     * and makes the linear radial member density {@code count/R = A + B·R}
     * vary linearly with the radius. There is no piecewise interpolation and
     * no quantized grid: the population GROWS continuously (the manager's
     * growth clock), every client re-derives this radius every frame from its
     * interpolated count, and a quantized value would make the expanding
     * shell jump in discrete steps. The small-count result is floored at 2.
     */
    public static float vortexRadius(double count) {
        double generated = Math.max(0.0, count);
        double discriminant = RADIUS_COUNT_PER_BLOCK * RADIUS_COUNT_PER_BLOCK
                + 4.0 * RADIUS_DENSITY_SLOPE * generated;
        double radius = (-RADIUS_COUNT_PER_BLOCK + Math.sqrt(discriminant))
                / (2.0 * RADIUS_DENSITY_SLOPE);
        return (float) Math.max(2.0, Math.min(RADIUS_MAX, radius));
    }

    /**
     * Vortex spin coefficient. The typhoon geometry scales purely
     * proportionally with the radius (reach = 1.15·R at the outermost fringe),
     * so a spin rate {@code ω = SPIN_K / R} holds the fringe tangential speed
     * at {@code 0.85 × 6 b/s} — inside the members' hard speed cap with a 15%
     * margin for the conveyor's radial/vertical components — at EVERY storm
     * size. NOT a per-storm constant: the current radius feeds it each frame,
     * and the rotation PHASE is accumulated by the growth-law integral on the
     * runtime side (never as {@code ω * timeSec}, which would teleport the
     * pattern whenever R moves).
     */
    public static final float SPIN_K = 0.85f * 6f / 1.15f;

    /**
     * Vortex spin rate at the given CURRENT radius, signed by the seed's low
     * bit (handedness). The magnitude is {@link #SPIN_K} / R — the phase
     * integration itself lives on the runtime (growth-law integral); this is
     * the instantaneous rate for the servo's target-velocity term.
     */
    public static float vortexOmega(double radiusNow, int seed) {
        float mag = SPIN_K / (float) Math.max(radiusNow, 1.0);
        return (seed & 1) == 0 ? mag : -mag;
    }

    private static double boundedGrowthRate(double rate) {
        return Double.isFinite(rate)
                ? Math.clamp(rate, 0.0, ServerConfig.MAX_STORM_GROWTH_PER_SECOND) : 0.0;
    }

    /** NBT serializer: sparse unavailable indices and parallel index/float-bits arrays for HP. */
    public static final class Serializer implements IAttachmentSerializer<CompoundTag, AllayStormData> {
        @Override
        public AllayStormData read(IAttachmentHolder holder, CompoundTag tag, HolderLookup.Provider provider) {
            var data = readAt(tag, holder instanceof net.minecraft.world.level.Level level ? level.getGameTime() : 0);
            if (data.active) data.hands.read(tag, provider, data.count, data.dead);
            return data;
        }

        public AllayStormData readAt(CompoundTag tag, long loadTime) {
            AllayStormData d = new AllayStormData();
            if (!tag.getBoolean("Active")) return d;
            if (!tag.contains("Anchor", Tag.TAG_LONG) || !tag.contains("Count", Tag.TAG_INT)
                    || !tag.contains("Seed", Tag.TAG_INT) || !tag.contains("CreatedAt", Tag.TAG_LONG)
                    || tag.getLong("CreatedAt") < 0 || tag.getInt("Count") <= 0
                    || tag.getInt("Count") > MAX_COUNT || (tag.getInt("Seed") & ~SEED_MASK) != 0) {
                LogUtils.getLogger().warn("Ignoring active Allay Storm with an invalid saved definition");
                return d;
            }
            d.active = true;
            d.anchor = BlockPos.of(tag.getLong("Anchor"));
            d.count = tag.getInt("Count");
            d.stormSeed = tag.getInt("Seed");
            d.createdAtGameTime = tag.getLong("CreatedAt");
            if (d.count >= RiftRules.OPEN_COUNT && tag.contains("RiftOpenedAt", Tag.TAG_LONG)) {
                long openedAt = tag.getLong("RiftOpenedAt");
                if (openedAt >= 0 && openedAt <= loadTime) d.riftOpenedAt = openedAt;
            }
            readPhaseLaw(d, tag, loadTime);
            int[] deadIdx = tag.getIntArray("Dead");
            for (int i : deadIdx)
                if (i >= 0 && i < d.count)
                    d.dead.set(i);
            for (int i : tag.getIntArray("Paused"))
                if (i >= 0 && i < d.count) {
                    d.dead.set(i);
                    d.paused.set(i);
                }
            int[] hpIdx = tag.getIntArray("HpIdx");
            int[] hpBits = tag.getIntArray("HpBits");
            int n = Math.min(hpIdx.length, hpBits.length);
            for (int i = 0; i < n; i++) {
                int member = hpIdx[i];
                float health = Float.intBitsToFloat(hpBits[i]);
                if (member >= 0 && member < d.count && !d.dead.get(member)
                        && Float.isFinite(health) && health > 0) d.hp.put(member, health);
            }
            for (var entry : tag.getList("SpellState", Tag.TAG_COMPOUND)) {
                var row = (CompoundTag) entry;
                if (!row.contains("Member", Tag.TAG_INT) || !row.contains("Entity", Tag.TAG_COMPOUND)) continue;
                int i = row.getInt("Member");
                if (i >= 0 && i < d.count && !d.dead.get(i)) d.spellState.put(i, row.getCompound("Entity"));
            }
            for (var entry : tag.getList("OriginalAllays", Tag.TAG_COMPOUND)) {
                var row = (CompoundTag) entry;
                if (!row.contains("Member", Tag.TAG_INT)) continue;
                int i = row.getInt("Member");
                if (i >= 0 && i < d.count && row.hasUUID("UUID")) d.originalAllays.put(i, row.getUUID("UUID"));
            }
            return d;
        }

        private static void readPhaseLaw(AllayStormData d, CompoundTag tag, long loadTime) {
            boolean hasRate = tag.contains("GrowthRate", Tag.TAG_DOUBLE);
            double rate = tag.getDouble("GrowthRate");
            boolean validRate = hasRate && Float.isFinite((float) rate) && rate >= 0;
            int ceiling = tag.getInt("FinalCount");
            boolean validCeiling = tag.contains("FinalCount", Tag.TAG_INT)
                    && ceiling >= d.count && ceiling <= MAX_COUNT;
            d.growthPerSecond = validRate && validCeiling ? boundedGrowthRate(rate) : 0.0;
            d.finalCount = validRate && validCeiling ? ceiling : d.count;

            boolean hasPhaseStart = tag.contains("PhaseStartedAt");
            long start = hasPhaseStart ? tag.getLong("PhaseStartedAt") : d.createdAtGameTime;
            float radius = tag.getFloat("CreationRadius");
            float currentRadius = vortexRadius(d.count);
            if (validRate && validCeiling && d.growthPerSecond == rate
                    && (!hasPhaseStart || tag.contains("PhaseStartedAt", Tag.TAG_LONG))
                    && start >= 0 && start <= loadTime
                    && tag.contains("CreationRadius", Tag.TAG_FLOAT)
                    && Float.isFinite(radius) && radius >= 2 && radius <= currentRadius
                    && (rate > 0 || radius == currentRadius)) {
                d.creationRadius = radius;
                if (hasPhaseStart) d.phaseStartOverride = start;
            } else {
                // Restart the calculable phase, not the storm. Member UUIDs and saved
                // geode flights refer to the original creation tick and seed.
                d.phaseStartOverride = Math.max(0, loadTime);
                d.creationRadius = currentRadius;
                LogUtils.getLogger().warn("Rebased Allay Storm phase at game tick {} (generation {}, seed {})",
                        d.phaseStartOverride, d.createdAtGameTime, d.stormSeed);
            }
            d.finalRadius = d.growthPerSecond > 0 ? vortexRadius(d.finalCount) : d.creationRadius;
        }

        @Override
        public CompoundTag write(AllayStormData d, HolderLookup.Provider provider) {
            if (!d.active) return null;
            CompoundTag tag = new CompoundTag();
            tag.putBoolean("Active", true);
            d.hands.write(tag, provider);
            tag.putLong("Anchor", d.anchor.asLong());
            tag.putInt("Count", d.count);
            tag.putInt("Seed", d.stormSeed);
            tag.putFloat("CreationRadius", d.creationRadius);
            tag.putInt("FinalCount", d.finalCount);
            tag.putDouble("GrowthRate", d.growthPerSecond);
            tag.putLong("CreatedAt", d.createdAtGameTime);
            if (d.phaseStartOverride >= 0) tag.putLong("PhaseStartedAt", d.phaseStartOverride);
            tag.putLong("RiftOpenedAt", d.riftOpenedAt);
            if (!d.dead.isEmpty()) tag.putIntArray("Dead", d.dead.stream().toArray());
            if (!d.paused.isEmpty()) tag.putIntArray("Paused", d.paused.stream().toArray());
            if (!d.hp.isEmpty()) {
                int[] hpIdx = new int[d.hp.size()];
                int[] hpBits = new int[d.hp.size()];
                int o = 0;
                for (var e : d.hp.int2FloatEntrySet()) {
                    hpIdx[o] = e.getIntKey();
                    hpBits[o] = Float.floatToIntBits(e.getFloatValue());
                    o++;
                }
                tag.putIntArray("HpIdx", hpIdx);
                tag.putIntArray("HpBits", hpBits);
            }
            if (!d.spellState.isEmpty()) {
                var rows = new net.minecraft.nbt.ListTag();
                for (var entry : d.spellState.int2ObjectEntrySet()) {
                    var row = new CompoundTag();
                    row.putInt("Member", entry.getIntKey());
                    row.put("Entity", entry.getValue());
                    rows.add(row);
                }
                tag.put("SpellState", rows);
            }
            if (!d.originalAllays.isEmpty()) {
                var rows = new net.minecraft.nbt.ListTag();
                d.originalAllays.int2ObjectEntrySet().forEach(entry -> {
                    var row = new CompoundTag();
                    row.putInt("Member", entry.getIntKey());
                    row.putUUID("UUID", entry.getValue());
                    rows.add(row);
                });
                tag.put("OriginalAllays", rows);
            }
            return tag;
        }
    }
}
