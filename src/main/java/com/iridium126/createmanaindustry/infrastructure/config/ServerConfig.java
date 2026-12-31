package com.iridium126.createmanaindustry.infrastructure.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

import org.jetbrains.annotations.Nullable;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.tterrag.registrate.builders.BlockBuilder;
import com.tterrag.registrate.util.nullness.NonNullUnaryOperator;

import it.unimi.dsi.fastutil.objects.Object2DoubleMap;
import it.unimi.dsi.fastutil.objects.Object2DoubleOpenHashMap;
import net.createmod.catnip.registry.RegisteredObjectsHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.ModConfigSpec.ConfigValue;

/**
 * Server-authoritative gameplay config ({@code createmanaindustry-server.toml}),
 * synced to clients by NeoForge so every player sees the server's values.
 * <p>
 * Grouped by subsystem. The {@code impact}/{@code capacity} stress groups are
 * built lazily by {@link #build()} because their entries are fed by
 * {@link #setImpact}/{@link #setCapacity} during block registration — a
 * {@code static final} spec would be built too early and come out empty.
 */
@EventBusSubscriber(modid = CreateManaIndustry.MODID)
public final class ServerConfig {

    public enum HexJitMode { OFF, PROFILE, AUTO }

    // ---- defaults (single source for the spec and the runtime fields) ------

    public static final long DEFAULT_CYPHER_MAX_MEDIA = 6_400_000L;
    public static final long DEFAULT_TRINKET_MAX_MEDIA = 76_800_000L;
    public static final long DEFAULT_ARTIFACT_MAX_MEDIA = 921_600_000L;
    public static final long DEFAULT_BATTERY_MAX_MEDIA = 921_600_000L;
    public static final double DEFAULT_BATTERY_ANIMA_CAPACITY_RATIO = 0.125;
    public static final double DEFAULT_PACKAGE_MAIN_THREAD_BUDGET_MS = 10.0;
    public static final int DEFAULT_STORM_GEODE_MAX_PURSUERS = 64;
    public static final int DEFAULT_STORM_BLAST_DROP_SAMPLES = 4;
    /** Upper bound for {@code stormGrowthPerSecond}; shared with StormOuterLoop's admission rate. */
    public static final double MAX_STORM_GROWTH_PER_SECOND = 2000.0;

    public static volatile HexJitMode hexJitMode = HexJitMode.OFF;
    public static volatile int hexTrickMaxDepth = 32;
    private static ModConfigSpec.IntValue HEX_TRICK_MAX_DEPTH;
    public static volatile int hexJitThreshold = 64;
    public static volatile int hexJitMaxUnits = 1024;
    public static volatile long hexJitByteBudget = 16L << 20;
    public static volatile boolean hexJitCompileActions;
    public static volatile boolean hexJitSkipObservers = true;
    public static volatile boolean hexJitCoalesceDecorations = true;
    public static volatile boolean hexJitCoalesceStaffSounds = true;
    public static volatile boolean hexJitBatchAddMotion;
    public static volatile boolean hexJitFastAddMotionArguments = true;
    public static volatile boolean hexJitMemoAddMotionNormalization;
    public static volatile boolean hexJitFastTickAction = true;
    public static volatile boolean hexJitCombineTickSideEffects = true;
    public static volatile boolean hexJitCacheMaxOpCount = true;
    public static volatile boolean hexJitReuseTickUserData = true;
    public static volatile boolean hexJitBatchTickCounterWrites;
    public static volatile boolean hexJitLoopFastTickCounter = true;
    public static volatile boolean hexJitCacheTickStackPop;
    public static volatile boolean hexJitReuseTickMediaScan = true;
    public static volatile boolean hexJitFastHexOPMediaPool = true;
    public static volatile boolean hexJitBatchTickPersonalMediaWrites = true;
    public static volatile boolean hexJitCacheTickMediaHolder = true;
    public static volatile boolean hexJitCacheTickMediaAvailability = true;
    public static volatile boolean hexJitDirectTickMediaPreflight = true;
    public static volatile boolean hexJitDirectTickMediaExtraction = true;
    public static volatile boolean hexJitCacheTickChunk = true;
    public static volatile boolean hexJitCacheTickRangeCheck = true;
    public static volatile boolean hexJitCacheTickBlockEligibility;
    public static volatile boolean hexJitCacheBuddingAmethystState = true;
    public static volatile boolean hexJitLoopSpecialization = true;
    public static volatile boolean hexJitLoopTickDispatch = true;
    public static volatile boolean hexJitLoopTickBatch = true;
    public static volatile boolean hexJitCollectMetrics;
    public static volatile boolean hexJitCoalesceEvalSounds;
    public static volatile boolean hexJitSkipEmptyPostExecution = true;
    public static volatile boolean hexJitFastSpendMediaTrigger = true;
    public static volatile boolean hexJitCacheActionResourceKeys;
    public static volatile boolean hexJitCacheActionTagMembership = true;
    public static volatile boolean hexJitCacheActionPrechecks;
    public static volatile boolean hexJitFastStackValidation = true;
    public static volatile boolean hexJitCacheStackMetrics = true;
    public static volatile boolean hexJitCacheStackValidationResults = true;
    public static volatile boolean hexJitReuseFrameTail = true;
    public static volatile boolean hexJitFastSpecialHandlerMath = true;
    public static volatile boolean hexJitFastSpecialHandlerLookup = true;
    public static volatile boolean hexJitFastNumberLiterals = true;
    public static volatile boolean hexJitCacheNormalPatternLookup = true;
    public static volatile boolean hexJitCachePerWorldPatternLookup = true;

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();
    private static final ModConfigSpec.DoubleValue PACKAGE_MAIN_THREAD_BUDGET_MS;
    public static volatile boolean packageGpuAuthority;
    public static volatile double packageMainThreadBudgetMs = 10.0;

    // ---- fluid -------------------------------------------------------------

    private static ModConfigSpec.IntValue MANA_PER_BUCKET;
    private static ModConfigSpec.IntValue MEDIA_PER_BUCKET;
    private static ModConfigSpec.IntValue ANIMA_PER_BUCKET;
    private static ModConfigSpec.IntValue SOURCE_PER_BUCKET;

    // ---- kinetics ----------------------------------------------------------

    private static ModConfigSpec.DoubleValue MANA_PER_STRESS;
    private static ModConfigSpec.DoubleValue KINETIC_STRESS_TRICK_MANA_MULTIPLIER;

    // ---- mist --------------------------------------------------------------

    private static ModConfigSpec.IntValue MIST_MAX_RADIUS;
    private static ModConfigSpec.IntValue MIST_FLUID_PER_TICK;
    private static ModConfigSpec.DoubleValue MIST_BASE_CONCENTRATION;
    private static ModConfigSpec.DoubleValue CONDENSE_EFFICIENCY;

    // ---- allayBurner -------------------------------------------------------

    private static ModConfigSpec.IntValue MEDIA_CONSUMED_PER_TICK;
    private static ModConfigSpec.IntValue ALLAY_BURNER_MIST_RADIUS;
    private static ModConfigSpec.IntValue ALLAY_BURNER_MIST_PER_TICK;

    // ---- allayStorm --------------------------------------------------------

    private static ModConfigSpec.DoubleValue STORM_CORRECTION_HZ;
    private static ModConfigSpec.IntValue STORM_MAX_COUNT;
    private static ModConfigSpec.BooleanValue STORM_SUMMON_VANILLA, STORM_SUMMON_BURNERS, STORM_SUMMON_BIOTECH;
    private static ModConfigSpec.BooleanValue STORM_SPELL_SUMMON;
    private static ModConfigSpec.IntValue STORM_SPELL_THRESHOLD;
    private static ModConfigSpec.IntValue STORM_LOD_MAX_DISTANCE;
    private static ModConfigSpec.DoubleValue STORM_GROWTH_PER_SECOND;
    private static ModConfigSpec.DoubleValue STORM_HELIX_CHANCE;
    private static ModConfigSpec.DoubleValue STORM_HELIX_INTERVAL_MIN;
    private static ModConfigSpec.DoubleValue STORM_HELIX_INTERVAL_MAX;
    private static ModConfigSpec.DoubleValue STORM_DOME_CHANCE;
    private static ModConfigSpec.DoubleValue STORM_DOME_INTERVAL_MIN;
    private static ModConfigSpec.DoubleValue STORM_DOME_INTERVAL_MAX;
    private static ModConfigSpec.DoubleValue STORM_STARFALL_INTERVAL;
    private static ModConfigSpec.DoubleValue STORM_STARFALL_CHANCE;
    private static ModConfigSpec.IntValue STORM_STARFALL_ACTIVE;
    private static ModConfigSpec.DoubleValue STORM_RING_INTERVAL, STORM_RING_CHANCE, STORM_RING_BEAM_DAMAGE;
    private static ModConfigSpec.IntValue STORM_RING_ACTIVE;
    private static ModConfigSpec.IntValue STORM_GEODE_LIMIT;
    private static ModConfigSpec.IntValue STORM_GEODE_MAX_PURSUERS;
    private static ModConfigSpec.DoubleValue STORM_GEODE_INTERVAL_MIN, STORM_GEODE_INTERVAL_MAX, STORM_GEODE_CHANCE;
    private static ModConfigSpec.DoubleValue STORM_SPHERE_INTERVAL_MIN, STORM_SPHERE_INTERVAL_MAX, STORM_SPHERE_CHANCE;
    private static ModConfigSpec.IntValue STORM_BLAST_DROP_SAMPLES, STORM_CRATER_RADIUS, STORM_FRAGMENT_LIMIT;
    private static ModConfigSpec.DoubleValue STORM_WAVE_DAMAGE;
    private static ModConfigSpec.DoubleValue STORM_WAVE_RANGE;
    private static ModConfigSpec.IntValue STORM_CHASE_Y;

    // ---- hexIntegration ----------------------------------------------------

    private static ModConfigSpec.LongValue CYPHER_MAX_MEDIA;
    private static ModConfigSpec.LongValue TRINKET_MAX_MEDIA;
    private static ModConfigSpec.LongValue ARTIFACT_MAX_MEDIA;
    private static ModConfigSpec.LongValue BATTERY_MAX_MEDIA;
    private static ModConfigSpec.DoubleValue BATTERY_ANIMA_CAPACITY_RATIO;
    private static ModConfigSpec.ConfigValue<List<? extends String>> PARTITION_MOVEMENT_EXEMPT;
    private static ModConfigSpec.IntValue YSM_APPLY_CRYSTALS;
    private static ModConfigSpec.IntValue YSM_EXPORT_CRYSTALS;
    private static ModConfigSpec.IntValue HEX_JIT_THRESHOLD;
    private static ModConfigSpec.IntValue HEX_JIT_MAX_UNITS;
    private static ModConfigSpec.IntValue HEX_JIT_BYTE_BUDGET_MIB;
    private static ModConfigSpec.BooleanValue HEX_JIT_COMPILE_ACTIONS;
    private static ModConfigSpec.BooleanValue HEX_JIT_SKIP_OBSERVERS;
    private static ModConfigSpec.BooleanValue HEX_JIT_COALESCE_DECORATIONS;
    private static ModConfigSpec.BooleanValue HEX_JIT_COALESCE_STAFF_SOUNDS;
    private static ModConfigSpec.BooleanValue HEX_JIT_BATCH_ADD_MOTION;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_ADD_MOTION_ARGUMENTS;
    private static ModConfigSpec.BooleanValue HEX_JIT_MEMO_ADD_MOTION_NORMALIZATION;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_TICK_ACTION;
    private static ModConfigSpec.BooleanValue HEX_JIT_COMBINE_TICK_SIDE_EFFECTS;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_MAX_OP_COUNT;
    private static ModConfigSpec.BooleanValue HEX_JIT_REUSE_TICK_USER_DATA;
    private static ModConfigSpec.BooleanValue HEX_JIT_BATCH_TICK_COUNTER_WRITES;
    private static ModConfigSpec.BooleanValue HEX_JIT_LOOP_FAST_TICK_COUNTER;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_TICK_STACK_POP;
    private static ModConfigSpec.BooleanValue HEX_JIT_REUSE_TICK_MEDIA_SCAN;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_HEXOP_MEDIA_POOL;
    private static ModConfigSpec.BooleanValue HEX_JIT_BATCH_TICK_PERSONAL_MEDIA_WRITES;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_TICK_MEDIA_HOLDER;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_TICK_MEDIA_AVAILABILITY;
    private static ModConfigSpec.BooleanValue HEX_JIT_DIRECT_TICK_MEDIA_PREFLIGHT;
    private static ModConfigSpec.BooleanValue HEX_JIT_DIRECT_TICK_MEDIA_EXTRACTION;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_TICK_CHUNK;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_TICK_RANGE_CHECK;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_TICK_BLOCK_ELIGIBILITY;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_BUDDING_AMETHYST_STATE;
    private static ModConfigSpec.BooleanValue HEX_JIT_LOOP_SPECIALIZATION;
    private static ModConfigSpec.BooleanValue HEX_JIT_LOOP_TICK_DISPATCH;
    private static ModConfigSpec.BooleanValue HEX_JIT_LOOP_TICK_BATCH;
    private static ModConfigSpec.BooleanValue HEX_JIT_COLLECT_METRICS;
    private static ModConfigSpec.BooleanValue HEX_JIT_COALESCE_EVAL_SOUNDS;
    private static ModConfigSpec.BooleanValue HEX_JIT_SKIP_EMPTY_POST_EXECUTION;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_SPEND_MEDIA_TRIGGER;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_ACTION_RESOURCE_KEYS;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_ACTION_TAG_MEMBERSHIP;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_ACTION_PRECHECKS;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_STACK_VALIDATION;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_STACK_METRICS;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_STACK_VALIDATION_RESULTS;
    private static ModConfigSpec.BooleanValue HEX_JIT_REUSE_FRAME_TAIL;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_SPECIAL_HANDLER_MATH;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_SPECIAL_HANDLER_LOOKUP;
    private static ModConfigSpec.BooleanValue HEX_JIT_FAST_NUMBER_LITERALS;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_NORMAL_PATTERN_LOOKUP;
    private static ModConfigSpec.BooleanValue HEX_JIT_CACHE_PER_WORLD_PATTERN_LOOKUP;

    static {
        BUILDER.comment("Startup switches read before any config is loaded, plus the server package processing budget. Changing a switch requires a full process restart.").push("experimental");
        BUILDER.comment("Enable server-side GPU package authority and its Mixins. Requires a full process restart.")
                .worldRestart().define("serverPackages", false);
        BUILDER.comment("OFF skips the Hex JIT Mixins; PROFILE collects hot calls; AUTO enables tiered compilation. Requires a full process restart.")
                .worldRestart().defineEnum("hexJitMode", HexJitMode.OFF);
        PACKAGE_MAIN_THREAD_BUDGET_MS=BUILDER
                .comment("Maximum server main-thread time spent on each bounded GPU package processing pass per tick, in milliseconds.")
                .defineInRange("mainThreadBudgetMs",DEFAULT_PACKAGE_MAIN_THREAD_BUDGET_MS,0.25,50.0);
        BUILDER.pop();

        BUILDER.comment("Fluid conversion ratios — how much mana/media/source/anima one bucket holds.").push("fluid");
        ANIMA_PER_BUCKET = BUILDER.comment("Anima contained in 1000 mB of Liquid Soul. 每桶液态灵魂所含的 Anima。")
                .defineInRange("animaPerBucket", 32, 1, 1000000);
        MANA_PER_BUCKET = BUILDER
                .comment("The amount of mana contained in one bucket (1000mB) of Liquid Mana.")
                .defineInRange("manaPerBucket", 2048, 2048, 81920);
        MEDIA_PER_BUCKET = BUILDER
                .comment("The amount of media contained in one bucket (1000mB) of Liquid Media.")
                .defineInRange("mediaPerBucket", 400000, 1000, Integer.MAX_VALUE);
        SOURCE_PER_BUCKET = BUILDER
                .comment("The amount of source contained in one bucket (1000mB) of Liquid Source.")
                .defineInRange("sourcePerBucket", 1000, 100, 1000000);
        BUILDER.pop();

        BUILDER.comment("Kinetic-to-mana conversion and the kinetic stress trick.").push("kinetics");
        MANA_PER_STRESS = BUILDER
                .comment("Mana added per stress unit consumed each tick when converting kinetic stress into knot mana.")
                .defineInRange("manaPerStress", 0.001, 0.0, 1000.0);
        KINETIC_STRESS_TRICK_MANA_MULTIPLIER = BUILDER
                .comment("The multiplier applied to the kinetic stress mana trick when costing mana.")
                .defineInRange("kineticStressTrickManaMultiplier", 2.0, 0.0, 1000.0);
        BUILDER.pop();

        BUILDER.comment("Volumetric mist field behaviour (atomizer, condenser, burner).").push("mist");
        MIST_MAX_RADIUS = BUILDER
                .comment("Maximum Euclidean radius (in blocks) of the mist field around an active Kinetic Atomizer.")
                .defineInRange("mistMaxRadius", 16, 1, 32);
        MIST_FLUID_PER_TICK = BUILDER
                .comment("Base fluid amount (mB) consumed per tick when the atomizer is running at 256 RPM. Scales linearly with actual speed.")
                .defineInRange("mistFluidPerTick", 8, 1, 1000);
        MIST_BASE_CONCENTRATION = BUILDER
                .comment("Base concentration at distance 0 from the atomizer. Used in the formula: concentration = base * (1 - distance / radius).")
                .defineInRange("mistBaseConcentration", 1.0, 0.0, 1000.0);
        CONDENSE_EFFICIENCY = BUILDER
                .comment("Base amount (mB/tick) of mist fluid condensed per unit of concentration when water flows through a Condenser.")
                .defineInRange("condenseEfficiency", 5.0, 0.0, 1000.0);
        BUILDER.pop();

        BUILDER.comment("Allay Burner fuel consumption and the Liquid Soul mist it emits.").push("allayBurner");
        MEDIA_CONSUMED_PER_TICK = BUILDER
                .comment("Media consumed per tick while the Allay Burner is burning. Drives the burn duration of every fuel: an item worth N media burns N / mediaConsumedPerTick ticks, and 1 mB of Liquid Media burns (mediaPerBucket / 1000) / mediaConsumedPerTick ticks.")
                .defineInRange("mediaConsumedPerTick", 50, 1, 10000);
        ALLAY_BURNER_MIST_RADIUS = BUILDER
                .comment("Radius (in blocks) of the Liquid Soul mist field emitted while the Allay Burner is burning.")
                .defineInRange("allayBurnerMistRadius", 4, 1, 32);
        ALLAY_BURNER_MIST_PER_TICK = BUILDER
                .comment("Liquid Soul mist capacity (mB) added per tick by a burning Allay Burner.")
                .defineInRange("allayBurnerMistPerTick", 1, 1, 1000);
        BUILDER.pop();

        BUILDER.comment("Allay Storm — the GPU-driven boss swarm (population, persistence and network sync).").push("storm");
        STORM_CORRECTION_HZ = BUILDER
                .comment("Authoritative-client position correction snapshots per second for storm members near players. Higher values tighten cross-player position agreement at the cost of bandwidth. Delivered to the authority client with its assignment; changes apply from the next snapshot.")
                .defineInRange("stormCorrectionHz", 5.0, 0.5, 20.0);
        STORM_LOD_MAX_DISTANCE = BUILDER.comment("Maximum storm visual-only LOD subscription distance. 0 disables LOD synchronization.").defineInRange("stormLodMaxDistance",4096,0,8192);
        STORM_MAX_COUNT = BUILDER
                .comment("Maximum generated member population of a storm. The command's count argument is the INITIAL population; the storm then grows toward this ceiling (members killed along the way stay dead and keep consuming budget — the total number of members a storm ever generates is capped here). Also hard-clamps the command's initial count. Hard engine ceiling is 131072.")
                .defineInRange("stormMaxCount", 65536, 1024, 131072);
        STORM_SUMMON_VANILLA = BUILDER.define("stormSummonConvertVanillaAllays", true);
        STORM_SUMMON_BURNERS = BUILDER.define("stormSummonConvertBurnerAllays", true);
        STORM_SUMMON_BIOTECH = BUILDER.define("stormSummonConvertBiotechAllays", true);
        STORM_SPELL_SUMMON = BUILDER
                .comment("Whether the Returning the Mind great spell may finish an Allay Storm summoning ritual. When false the spell only restores the allay: no ritual attempt, no counter, no mishap.")
                .define("stormSpellSummon", true);
        STORM_SPELL_THRESHOLD = BUILDER
                .comment("Successful Returning the Mind runs inside ONE cast (one pattern evaluation batch) before the spell attempts the summoning ritual. Every later success in that cast retries the ritual; an already-active storm leaves the run as a plain restore.")
                .defineInRange("stormSpellThreshold", 64, 16, 4096);
        STORM_GROWTH_PER_SECOND = BUILDER
                .comment("Members the storm generates per second while below stormMaxCount (growth runs on the server tick regardless of whether any player is in range). New members spawn on a ring just outside the visible envelope and fly to their storm positions. 0 disables growth (storms spawn at their initial count and never grow).")
                .defineInRange("stormGrowthPerSecond", 20.0, 0.0, MAX_STORM_GROWTH_PER_SECOND);
        STORM_HELIX_CHANCE=BUILDER.comment("Helix probability per eligible player and opportunity. 每名合格玩家独立发动概率。").defineInRange("stormHelixChance",.5,0,1);
        STORM_HELIX_INTERVAL_MIN=BUILDER.comment("Minimum seconds between helix opportunities for one eligible player. A uniform random interval is sampled on first qualification and after every opportunity, including failed draws. Reversed bounds are sorted; equal bounds give a fixed interval. Changes apply to the next sampled interval.").defineInRange("stormHelixIntervalMin",30.,5.,600.);
        STORM_HELIX_INTERVAL_MAX=BUILDER.comment("Maximum seconds between helix opportunities for one eligible player; see stormHelixIntervalMin.").defineInRange("stormHelixIntervalMax",60.,5.,600.);
        STORM_DOME_INTERVAL_MIN=BUILDER.comment("Minimum seconds between dome opportunities for one eligible player. A uniform random interval is sampled on first qualification and after every opportunity, including failed draws. Reversed bounds are sorted; equal bounds give a fixed interval. Changes apply to the next sampled interval.").defineInRange("stormDomeIntervalMin",60.,5.,600.);
        STORM_DOME_INTERVAL_MAX=BUILDER.comment("Maximum seconds between dome opportunities for one eligible player; see stormDomeIntervalMin.").defineInRange("stormDomeIntervalMax",90.,5.,600.);
        STORM_DOME_CHANCE = BUILDER.comment("Dome probability per eligible player and opportunity. 每名合格玩家独立发动概率。").defineInRange("stormDomeChance", .5, 0, 1);
        STORM_STARFALL_INTERVAL=BUILDER.comment("Independent regional star rain opportunity interval in seconds per eligible player.").defineInRange("stormStarfallInterval",.5,.05,60);
        STORM_STARFALL_CHANCE=BUILDER.comment("Independent probability per eligible player and opportunity.").defineInRange("stormStarfallChance",.5,0,1);
        STORM_STARFALL_ACTIVE=BUILDER.comment("Maximum concurrent independent starfall columns, including their return flight. Engine ceiling is 64.").defineInRange("stormStarfallMaxActiveColumns",64,1,64);
        STORM_RING_INTERVAL=BUILDER.comment("Seconds between Mana Beam ring opportunities per eligible player.").defineInRange("stormManaRingInterval",2.,.05,60);
        STORM_RING_CHANCE=BUILDER.comment("Probability of a Mana Beam ring per eligible player and opportunity.").defineInRange("stormManaRingChance",.5,0,1);
        STORM_RING_ACTIVE=BUILDER.comment("Maximum active Mana Beam rings targeting players per storm. Geode excavation shares the 192-ring engine limit.").defineInRange("stormManaRingMaxActive",192,1,192);
        STORM_RING_BEAM_DAMAGE=BUILDER.comment("Direct Mana Beam damage in HP, before the separate storm explosion.").defineInRange("stormManaBeamDamage",4.,0,2048);
        STORM_GEODE_LIMIT=BUILDER.comment("Server-wide geode sublevel limit, including retained geodes and excavation reservations. Zero disables the attack.").defineInRange("stormGeodeMaxSublevels",32,0,64);
        STORM_GEODE_MAX_PURSUERS = BUILDER
                .comment("Maximum allays pursuing CARRY seats across all geode attacks and dimensions on this server.",
                        "When lowered, existing pursuers finish normally before more seats can be assigned.")
                .defineInRange("stormGeodeMaxPursuers", DEFAULT_STORM_GEODE_MAX_PURSUERS, 1, 256);
        STORM_GEODE_INTERVAL_MIN=BUILDER.comment("Minimum seconds between opportunities to launch a geode at an eligible player.").defineInRange("stormGeodeIntervalMin",30.,5.,600.);
        STORM_SPHERE_INTERVAL_MIN=BUILDER.comment("Minimum seconds between opportunities to launch an assembled sphere at an eligible player.").defineInRange("stormSphereIntervalMin",60.,5.,600.);
        STORM_GEODE_INTERVAL_MAX=BUILDER.comment("Maximum seconds between opportunities to launch a geode at an eligible player.").defineInRange("stormGeodeIntervalMax",60.,5.,600.);
        STORM_SPHERE_INTERVAL_MAX=BUILDER.comment("Maximum seconds between opportunities to launch an assembled sphere at an eligible player.").defineInRange("stormSphereIntervalMax",120.,5.,600.);
        STORM_GEODE_CHANCE=BUILDER.comment("Launch probability per eligible player and opportunity.").defineInRange("stormGeodeChance",.5,0,1);
        STORM_SPHERE_CHANCE=BUILDER.comment("Launch probability per eligible player and opportunity.").defineInRange("stormSphereChance",.5,0,1);
        STORM_CRATER_RADIUS = BUILDER.comment("Maximum terrain radius of a geode impact in blocks. Damage is independent.")
                .defineInRange("stormGeodeCraterRadius", 48, 1, 48);
        STORM_FRAGMENT_LIMIT = BUILDER.comment("Maximum loaded geode fragments across dimensions. Zero keeps only visual debris.")
                .defineInRange("stormGeodeFragmentLimit", 64, 0, 256);
        STORM_BLAST_DROP_SAMPLES = BUILDER
                .comment("Loot rolls per block state when storm blasts aggregate drops.",
                        "1 is the cheapest: one roll per state multiplied by the block count.",
                        "Higher values restore per-block randomness variance at the cost of extra loot-table calls.")
                .defineInRange("stormBlastDropSamples", DEFAULT_STORM_BLAST_DROP_SAMPLES, 1, 16);
        STORM_WAVE_DAMAGE = BUILDER
                .comment("Damage per starfall contact. Fixed (no variance). Routed through player.hurt with the createmanaindustry:storm_peck damage type, so vanilla invulnerability frames, armor, absorption and totems all apply — concurrent divers cannot burst through the 10-tick i-frame window.")
                .defineInRange("stormWaveDamage", 7.0, 0.0, 40.0);
        STORM_WAVE_RANGE = BUILDER
                .comment("Maximum distance from the chased center for a player to be eligible as a wave target (keeps dives inside the client visibility envelope so every active client can render the attack).")
                .defineInRange("stormWaveRange", 96.0, 16.0, 120.0);
        STORM_CHASE_Y = BUILDER
                .comment("Fixed altitude of the chased storm center (the typhoon is a sky storm pinned to this Y; the command input Y is overridden). Lower it and the storm may clip taller terrain — the wave corridor pathfinding routes dives around obstacles regardless.")
                .defineInRange("stormChaseY", 128, 40, 300);
        BUILDER.pop();

        BUILDER.comment("Hexcasting / Trickster integration: casting item capacities, cross-language bridge depth, battery Anima, Partition movement exemption, YSM model costs and the server-side Hex JIT.").push("hexIntegration");
        HEX_TRICK_MAX_DEPTH = BUILDER.comment("Maximum synchronous Hexcasting/Trickster language crossings (bridge depth).")
                .defineInRange("bridgeMaxDepth", 32, 1, 64);
        CYPHER_MAX_MEDIA = BUILDER
                .comment("Media an incomplete cypher can hold before pressing, in raw media units (1 amethyst dust = 10,000 media). The finished item keeps only the media actually poured in.")
                .defineInRange("cypherMaxMedia", DEFAULT_CYPHER_MAX_MEDIA, 10000L, Long.MAX_VALUE);
        TRINKET_MAX_MEDIA = BUILDER
                .comment("Media an incomplete trinket can hold before pressing, in raw media units (1 amethyst dust = 10,000 media). The finished item keeps only the media actually poured in.")
                .defineInRange("trinketMaxMedia", DEFAULT_TRINKET_MAX_MEDIA, 10000L, Long.MAX_VALUE);
        ARTIFACT_MAX_MEDIA = BUILDER
                .comment("Media an incomplete artifact can hold before pressing, in raw media units (1 amethyst dust = 10,000 media). The finished item keeps only the media actually poured in.")
                .defineInRange("artifactMaxMedia", DEFAULT_ARTIFACT_MAX_MEDIA, 10000L, Long.MAX_VALUE);
        BATTERY_MAX_MEDIA = BUILDER
                .comment("Media an incomplete media battery can hold before pressing, in raw media units (1 amethyst dust = 10,000 media). The finished battery keeps only the media actually poured in.")
                .defineInRange("batteryMaxMedia", DEFAULT_BATTERY_MAX_MEDIA, 10000L, Long.MAX_VALUE);
        BATTERY_ANIMA_CAPACITY_RATIO = BUILDER
                .comment("Anima a media battery can store per amethyst-dust-equivalent of its actual maximum media (maxMedia / 10,000). 电池每份紫水晶粉等价容量可储存的 Anima。")
                .defineInRange("batteryAnimaCapacityRatio", DEFAULT_BATTERY_ANIMA_CAPACITY_RATIO, 0.0, 1000.0);
        PARTITION_MOVEMENT_EXEMPT = BUILDER.comment("Entity IDs exempt from Partition movement barriers only; their passengers travel with them. Casting range and cost are unaffected. 分域移动豁免实体。").defineListAllowEmpty("partitionMovementExemptEntities", List.of("create:contraption","create:stationary_contraption","create:gantry_contraption","create:carriage_contraption"), () -> "minecraft:boat", value -> value instanceof String text && ResourceLocation.tryParse(text)!=null);
        YSM_APPLY_CRYSTALS = BUILDER
                .comment("Media cost of applying a temporary YSM model edit, expressed in charged-amethyst units and multiplied by Hexcasting's charged crystal media value.")
                .defineInRange("ysmApplyCrystalUnits", 1, 0, 64);
        YSM_EXPORT_CRYSTALS = BUILDER
                .comment("Media cost of exporting a YSM model, expressed in charged-amethyst units and multiplied by Hexcasting's charged crystal media value.")
                .defineInRange("ysmExportCrystalUnits", 1, 0, 64);
        BUILDER.comment("Server-side Hex JIT controls. These tune execution only; compiled calls preserve Hexcasting action semantics.").push("hexJit");
        HEX_JIT_THRESHOLD = BUILDER
                .comment("Valid executions at a shared call site before compilation is requested.")
                .defineInRange("hotThreshold", 64, 1, 1000000);
        HEX_JIT_MAX_UNITS = BUILDER
                .comment("Maximum compiled call sites retained at once.")
                .defineInRange("maxUnits", 1024, 1, 65536);
        HEX_JIT_BYTE_BUDGET_MIB = BUILDER
                .comment("Maximum generated class bytecode retained by the JIT, in MiB.")
                .defineInRange("bytecodeBudgetMiB", 16, 1, 256);
        HEX_JIT_COMPILE_ACTIONS = BUILDER
                .comment("Experimental ordinary Action call-site compilation; disabled because combined reference-cast AUTO/OFF measurements showed no repeatable net improvement.")
                .define("compileActions", false);
        HEX_JIT_SKIP_OBSERVERS = BUILDER
                .comment("Allow skipping only PostExecution observers that explicitly implement SkippablePostExecutionObserver.")
                .define("skipDeclaredObservers", true);
        HEX_JIT_COALESCE_DECORATIONS = BUILDER
                .comment("Within one JIT cast, emit only one copy of each identical Hexcasting particle spray and pigment.")
                .define("coalesceDecorations", true);
        HEX_JIT_COALESCE_STAFF_SOUNDS = BUILDER
                .comment("Within one AUTO JIT cast, play identical Staff callback sounds once. Unobserved duplicates may skip seed generation and pure intermediate callbacks, changing the sound RNG stream. Disable to retain original sound playback and RNG consumption.")
                .define("coalesceStaffSounds", true);
        HEX_JIT_BATCH_ADD_MOTION = BUILDER
                .comment("Batch repeated Hexcasting Add Motion vector writes while preserving ordered double additions.")
                .define("batchAddMotion", false);
        HEX_JIT_FAST_ADD_MOTION_ARGUMENTS = BUILDER
                .comment("Use a compact two-iota argument list for the stock Hexcasting Add Motion action after exact bytecode verification.")
                .define("fastAddMotionArguments", true);
        HEX_JIT_MEMO_ADD_MOTION_NORMALIZATION = BUILDER
                .comment("Reuse bit-identical Vec3 normalization results inside the stock Add Motion action after exact bytecode verification.")
                .define("memoAddMotionNormalization", false);
        HEX_JIT_FAST_TICK_ACTION = BUILDER
                .comment("Use the low-allocation execution path for this project's Hexcasting Tick action in AUTO mode.")
                .define("fastTickAction", true);
        HEX_JIT_COMBINE_TICK_SIDE_EFFECTS = BUILDER
                .comment("Combine Tick media extraction with its AttemptSpell side effect when AUTO casts have no post-execution observers.")
                .define("combineTickSideEffects", true);
        HEX_JIT_CACHE_MAX_OP_COUNT = BUILDER
                .comment("Cache Hexcasting's configured per-cast operation limit for one synchronous AUTO cast.")
                .define("cacheMaxOpCount", true);
        HEX_JIT_REUSE_TICK_USER_DATA = BUILDER
                .comment("Reuse a private Hexal Tick counter map during a cast when no execution observer can retain intermediate images.")
                .define("reuseTickUserData", true);
        HEX_JIT_BATCH_TICK_COUNTER_WRITES = BUILDER
                .comment("Experimental: defer Tick's per-cast counter NBT writes across adjacent loop-dispatched Tick actions; flush before another continuation, callback, or cast completion. Disabled by default because current benchmarks show no consistent speedup.")
                .define("batchTickCounterWrites", false);
        HEX_JIT_LOOP_FAST_TICK_COUNTER = BUILDER
                .comment("Use the validated cast-local Tick counter directly in consecutive loop-specialized Tick actions; disable to use the regular prepared NBT counter path.")
                .define("loopFastTickCounter", true);
        HEX_JIT_CACHE_TICK_STACK_POP = BUILDER
                .comment("Reuse a persistent VM stack predecessor after the same TreeList instance was appended during this cast. Disabled by default pending a reference-spell benchmark.")
                .define("cacheTickStackPop", false);
        HEX_JIT_REUSE_TICK_MEDIA_SCAN = BUILDER
                .comment("Reuse the source list from a successful simulated Tick media extraction for its immediate real extraction.")
                .define("reuseTickMediaScan", true);
        HEX_JIT_FAST_HEXOP_MEDIA_POOL = BUILDER
                .comment("Use HexOverpowered's personal media pool directly during eligible standard AUTO casts.")
                .define("fastHexOPMediaPool", true);
        HEX_JIT_BATCH_TICK_PERSONAL_MEDIA_WRITES = BUILDER
                .comment("Defer HexOverpowered personal media attribute writes during repeated Tick extraction while preserving ordered media reads and extraction callbacks.")
                .define("batchTickPersonalMediaWrites", true);
        HEX_JIT_CACHE_TICK_MEDIA_HOLDER = BUILDER
                .comment("Reuse the validated HexOverpowered personal media holder for the current cast.")
                .define("cacheTickMediaHolder", true);
        HEX_JIT_CACHE_TICK_MEDIA_AVAILABILITY = BUILDER
                .comment("Track HexOverpowered personal media remaining during one Tick loop to avoid repeated simulated reads; invalidate before other spell actions.")
                .define("cacheTickMediaAvailability", true);
        HEX_JIT_DIRECT_TICK_MEDIA_PREFLIGHT = BUILDER
                .comment("Directly simulate Tick's media preflight against HexOverpowered's pool when it covers the full scaled cost.")
                .define("directTickMediaPreflight", true);
        HEX_JIT_DIRECT_TICK_MEDIA_EXTRACTION = BUILDER
                .comment("Skip Hexcasting's outer media extraction dispatch for Tick when the prepared HexOverpowered pool covers the full cost and the standard environment has no media hooks.")
                .define("directTickMediaExtraction", true);
        HEX_JIT_CACHE_TICK_CHUNK = BUILDER
                .comment("Reuse Tick target positions and LevelChunks during one AUTO cast while reading the live block state on every Tick.")
                .define("cacheTickChunk", true);
        HEX_JIT_CACHE_TICK_RANGE_CHECK = BUILDER
                .comment("Reuse a successful Tick range check for the same Budding Amethyst target in standard player casts without range or execution observers; invalidate it before other spell effects.")
                .define("cacheTickRangeCheck", true);
        HEX_JIT_CACHE_TICK_BLOCK_ELIGIBILITY = BUILDER
                .comment("Cache the Tick acceleration deny-list decision for the current block during one AUTO cast.")
                .define("cacheTickBlockEligibility", false);
        HEX_JIT_CACHE_BUDDING_AMETHYST_STATE = BUILDER
                .comment("Reuse Budding Amethyst's unchanged block state during one AUTO cast and skip its block-entity lookup.")
                .define("cacheBuddingAmethystState", true);
        HEX_JIT_LOOP_SPECIALIZATION = BUILDER
                .comment("Reuse FrameEvaluate loop frames and immutable program tails during synchronous AUTO casts without post-execution observers.")
                .define("loopSpecialization", true);
        HEX_JIT_LOOP_TICK_DISPATCH = BUILDER
                .comment("Dispatch cached Tick patterns directly from repeated loop frames while retaining per-call environment and media prechecks.")
                .define("loopTickDispatch", true);
        HEX_JIT_LOOP_TICK_BATCH = BUILDER
                .comment("Collapse consecutive loop-specialized Tick VM steps into one frame evaluation while preserving each Tick action, media precheck, world effect, and op-limit check.")
                .define("loopTickBatch", true);
        HEX_JIT_COLLECT_METRICS = BUILDER
                .comment("Collect per-cast HexJIT optimization counters used for profiling and GameTests. Disable to avoid hot-loop counter writes.")
                .define("collectMetrics", false);
        HEX_JIT_COALESCE_EVAL_SOUNDS = BUILDER
                .comment("Skip rebuilding intermediate metacast result wrappers only when the cast environment has no post-execution observers to receive their sound.")
                .define("coalesceEvalSounds", false);
        HEX_JIT_SKIP_EMPTY_POST_EXECUTION = BUILDER
                .comment("Skip the per-pattern post-execution callback when a standard cast environment has no registered observers.")
                .define("skipEmptyPostExecution", true);
        HEX_JIT_FAST_SPEND_MEDIA_TRIGGER = BUILDER
                .comment("Skip Hexcasting's unused player loot-context construction for Spend Media advancement checks during AUTO casts; matching media thresholds still award normally.")
                .define("fastSpendMediaTrigger", true);
        HEX_JIT_CACHE_ACTION_RESOURCE_KEYS = BUILDER
                .comment("Reuse immutable registry resource keys created for Hexcasting action tag checks after exact HexUtils bytecode verification.")
                .define("cacheActionResourceKeys", false);
        HEX_JIT_CACHE_ACTION_TAG_MEMBERSHIP = BUILDER
                .comment("Cache registry tag membership results during AUTO casts until the registry/data-pack epoch changes.")
                .define("cacheActionTagMembership", true);
        HEX_JIT_CACHE_ACTION_PRECHECKS = BUILDER
                .comment("Reuse successful action precheck cost modifiers for immutable registry actions during one standard staff cast.")
                .define("cacheActionPrechecks", false);
        HEX_JIT_FAST_STACK_VALIDATION = BUILDER
                .comment("Use indexed validation for Hexcasting's immutable TreeList casting stacks after exact bytecode verification.")
                .define("fastStackValidation", true);
        HEX_JIT_CACHE_STACK_METRICS = BUILDER
                .comment("Cache serialization metrics for shared immutable TreeList2 segments during one cast after exact bytecode verification.")
                .define("cacheStackMetrics", true);
        HEX_JIT_CACHE_STACK_VALIDATION_RESULTS = BUILDER
                .comment("Reuse successful size checks for identical immutable casting stacks during one cast.")
                .define("cacheStackValidationResults", true);
        HEX_JIT_REUSE_FRAME_TAIL = BUILDER
                .comment("Reuse FrameEvaluate's immutable TreeList tail instead of slicing it twice for one step after exact upstream bytecode verification.")
                .define("reuseFrameTail", true);
        HEX_JIT_FAST_SPECIAL_HANDLER_MATH = BUILDER
                .comment("Avoid cloning Hexcasting's direction enum arrays during special-pattern matching after exact upstream bytecode verification.")
                .define("fastSpecialHandlerMath", true);
        HEX_JIT_FAST_SPECIAL_HANDLER_LOOKUP = BUILDER
                .comment("Cache the ordered special-handler factory registry while still evaluating every factory for each pattern.")
                .define("fastSpecialHandlerLookup", true);
        HEX_JIT_CACHE_NORMAL_PATTERN_LOOKUP = BUILDER
                .comment("Cache normal registry matches on immutable PatternIota instances until the pattern registry epoch changes.")
                .define("cacheNormalPatternLookup", true);
        HEX_JIT_CACHE_PER_WORLD_PATTERN_LOOKUP = BUILDER
                .comment("Cache deterministic per-world great-pattern matches on immutable PatternIota instances until the pattern registry epoch changes.")
                .define("cachePerWorldPatternLookup", true);
        HEX_JIT_FAST_NUMBER_LITERALS = BUILDER
                .comment("Use the verified zero-argument fast path for Hexcasting's built-in number-literal special handler.")
                .define("fastNumberLiterals", true);
        BUILDER.pop();
        BUILDER.pop();

    }

    // ---- stress values (formerly CMIStress) --------------------------------

    // IDs need to be used since configs load before block registration
    private static final Object2DoubleMap<ResourceLocation> DEFAULT_IMPACTS = new Object2DoubleOpenHashMap<>();
    private static final Object2DoubleMap<ResourceLocation> DEFAULT_CAPACITIES = new Object2DoubleOpenHashMap<>();

    private static final Map<ResourceLocation, ConfigValue<Double>> impacts = new HashMap<>();
    private static final Map<ResourceLocation, ConfigValue<Double>> capacities = new HashMap<>();

    /** Built lazily by {@link #build()} once block registration has populated the stress defaults. */
    public static ModConfigSpec SPEC;

    private ServerConfig() {}

    /**
     * Builds the config spec. Must be called after block registration so the
     * {@code impact}/{@code capacity} entries (fed by {@link #setImpact} /
     * {@link #setCapacity}) are present.
     */
    public static void build() {
        BUILDER.comment(".", SU, IMPACT_COMMENT).push("impact");
        DEFAULT_IMPACTS.forEach((id, value) -> impacts.put(id, BUILDER.define(id.getPath(), value)));
        BUILDER.pop();

        BUILDER.comment(".", SU, CAPACITY_COMMENT).push("capacity");
        DEFAULT_CAPACITIES.forEach((id, value) -> capacities.put(id, BUILDER.define(id.getPath(), value)));
        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    // ---- runtime values (server-side authority, synced to clients) ----------

    public static double manaPerStress = 0.001;
    public static int manaPerBucket = 2048;
    public static int mediaPerBucket = 400000;
    public static int animaPerBucket = 32;
    public static int sourcePerBucket = 1000;
    public static double kineticStressTrickManaMultiplier = 2.0;
    public static int mistMaxRadius = 16;
    public static int mistFluidPerTick = 8;
    public static double mistBaseConcentration = 1.0;
    public static double condenseEfficiency = 5.0;
    public static int mediaConsumedPerTick = 50;
    public static int allayBurnerMistRadius = 4;
    public static int allayBurnerMistPerTick = 1;
    public static double stormCorrectionHz = 5.0;
    public static int stormMaxCount = 65536;
    public static boolean stormSummonConvertVanillaAllays = true;
    public static boolean stormSummonConvertBurnerAllays = true;
    public static boolean stormSummonConvertBiotechAllays = true;
    public static boolean stormSpellSummon = true;
    public static int stormSpellThreshold = 64;
    public static int stormLodMaxDistance=4096;
    public static double stormGrowthPerSecond = 20.0;
    public static double stormHelixChance=.5;
    public static double stormDomeChance=.5;
    public static double stormHelixIntervalMin=30,stormHelixIntervalMax=60,stormDomeIntervalMin=60,stormDomeIntervalMax=90;
    public static double stormStarfallInterval=.5, stormStarfallChance=.5;
    public static int stormStarfallMaxActiveColumns=64;
    public static double stormRingInterval=2, stormRingChance=.5, stormRingBeamDamage=4;
    public static int stormRingMaxActive=192, stormGeodeMaxSublevels=32;
    public static volatile int stormGeodeMaxPursuers = DEFAULT_STORM_GEODE_MAX_PURSUERS;
    public static double stormGeodeIntervalMin=30, stormGeodeIntervalMax=60, stormGeodeChance=.5;
    public static double stormSphereIntervalMin=60, stormSphereIntervalMax=120, stormSphereChance=.5;
    public static volatile int stormGeodeCraterRadius = 48, stormGeodeFragmentLimit = 64;
    public static volatile int stormBlastDropSamples = DEFAULT_STORM_BLAST_DROP_SAMPLES;
    public static double stormWaveDamage = 7.0;
    public static double stormWaveRange = 96.0;
    public static int stormChaseY = 128;
    public static long cypherMaxMedia = DEFAULT_CYPHER_MAX_MEDIA;
    public static long trinketMaxMedia = DEFAULT_TRINKET_MAX_MEDIA;
    public static long artifactMaxMedia = DEFAULT_ARTIFACT_MAX_MEDIA;
    public static long batteryMaxMedia = DEFAULT_BATTERY_MAX_MEDIA;
    public static double batteryAnimaCapacityRatio = DEFAULT_BATTERY_ANIMA_CAPACITY_RATIO;
    public static volatile List<? extends String> partitionMovementExemptEntities = List.of("create:contraption","create:stationary_contraption","create:gantry_contraption","create:carriage_contraption");
    public static int ysmApplyCrystalUnits = 1;
    public static int ysmExportCrystalUnits = 1;

    // ---- stress accessors (BlockStressValues providers) --------------------

    @Nullable
    public static DoubleSupplier getImpact(Block block) {
        ResourceLocation id = RegisteredObjectsHelper.getKeyOrThrow(block);
        ConfigValue<Double> value = impacts.get(id);
        return value == null ? null : value::get;
    }

    @Nullable
    public static DoubleSupplier getCapacity(Block block) {
        ResourceLocation id = RegisteredObjectsHelper.getKeyOrThrow(block);
        ConfigValue<Double> value = capacities.get(id);
        return value == null ? null : value::get;
    }

    // ---- static helpers for block registration -----------------------------

    public static <B extends Block, P> NonNullUnaryOperator<BlockBuilder<B, P>> setNoImpact() {
        return setImpact(0.0);
    }

    public static <B extends Block, P> NonNullUnaryOperator<BlockBuilder<B, P>> setImpact(double value) {
        return builder -> {
            assertFromCMI(builder);
            DEFAULT_IMPACTS.put(CreateManaIndustry.modLoc(builder.getName()), value);
            return builder;
        };
    }

    public static <B extends Block, P> NonNullUnaryOperator<BlockBuilder<B, P>> setCapacity(double value) {
        return builder -> {
            assertFromCMI(builder);
            DEFAULT_CAPACITIES.put(CreateManaIndustry.modLoc(builder.getName()), value);
            return builder;
        };
    }

    private static void assertFromCMI(BlockBuilder<?, ?> builder) {
        if (!builder.getOwner().getModid().equals(CreateManaIndustry.MODID)) {
            throw new IllegalStateException(
                    "Non-" + CreateManaIndustry.MODID + " blocks cannot be added to CMI's config.");
        }
    }

    private static final String SU = "[in Stress Units]";
    private static final String IMPACT_COMMENT =
            "Configure the individual stress impact of mechanical blocks. Note that this cost is doubled for every speed increase it receives.";
    private static final String CAPACITY_COMMENT = "Configure how much stress a source can accommodate for.";

    @SubscribeEvent
    static void onLoad(ModConfigEvent event) {
        // Only Loading/Reloading have a loaded backing config; Unloading would throw
        // "Cannot get config value before config is loaded" on every server stop.
        if (event.getConfig().getSpec() == SPEC
                && (event instanceof ModConfigEvent.Loading || event instanceof ModConfigEvent.Reloading)) {
            manaPerStress = MANA_PER_STRESS.get();
            manaPerBucket = MANA_PER_BUCKET.get();
            mediaPerBucket = MEDIA_PER_BUCKET.get();
            animaPerBucket = ANIMA_PER_BUCKET.get();
            sourcePerBucket = SOURCE_PER_BUCKET.get();
            kineticStressTrickManaMultiplier = KINETIC_STRESS_TRICK_MANA_MULTIPLIER.get();
            mistMaxRadius = MIST_MAX_RADIUS.get();
            mistFluidPerTick = MIST_FLUID_PER_TICK.get();
            mistBaseConcentration = MIST_BASE_CONCENTRATION.get();
            condenseEfficiency = CONDENSE_EFFICIENCY.get();
            mediaConsumedPerTick = MEDIA_CONSUMED_PER_TICK.get();
            allayBurnerMistRadius = ALLAY_BURNER_MIST_RADIUS.get();
            allayBurnerMistPerTick = ALLAY_BURNER_MIST_PER_TICK.get();
            stormCorrectionHz = STORM_CORRECTION_HZ.get();
            packageGpuAuthority = ExperimentalStartup.settings().serverPackages();
            packageMainThreadBudgetMs=PACKAGE_MAIN_THREAD_BUDGET_MS.get();
            stormMaxCount = STORM_MAX_COUNT.get();
            stormSummonConvertVanillaAllays = STORM_SUMMON_VANILLA.get();
            stormSummonConvertBurnerAllays = STORM_SUMMON_BURNERS.get();
            stormSummonConvertBiotechAllays = STORM_SUMMON_BIOTECH.get();
            stormSpellSummon = STORM_SPELL_SUMMON.get();
            stormSpellThreshold = STORM_SPELL_THRESHOLD.get();
            stormLodMaxDistance=STORM_LOD_MAX_DISTANCE.get();
            stormGrowthPerSecond = STORM_GROWTH_PER_SECOND.get();
            stormHelixIntervalMin=Math.min(STORM_HELIX_INTERVAL_MIN.get(),STORM_HELIX_INTERVAL_MAX.get());stormHelixIntervalMax=Math.max(STORM_HELIX_INTERVAL_MIN.get(),STORM_HELIX_INTERVAL_MAX.get());
            stormDomeIntervalMin=Math.min(STORM_DOME_INTERVAL_MIN.get(),STORM_DOME_INTERVAL_MAX.get());stormDomeIntervalMax=Math.max(STORM_DOME_INTERVAL_MIN.get(),STORM_DOME_INTERVAL_MAX.get());
            stormHelixChance=STORM_HELIX_CHANCE.get();
            stormDomeChance=STORM_DOME_CHANCE.get();
            stormStarfallInterval=STORM_STARFALL_INTERVAL.get();stormStarfallChance=STORM_STARFALL_CHANCE.get();
            stormStarfallMaxActiveColumns=STORM_STARFALL_ACTIVE.get();
            stormRingInterval=STORM_RING_INTERVAL.get();
            stormRingChance=STORM_RING_CHANCE.get();
            stormRingMaxActive=STORM_RING_ACTIVE.get();
            stormGeodeMaxSublevels=STORM_GEODE_LIMIT.get();
            stormGeodeMaxPursuers = STORM_GEODE_MAX_PURSUERS.get();
            stormGeodeIntervalMin=STORM_GEODE_INTERVAL_MIN.get();
            stormSphereIntervalMin=STORM_SPHERE_INTERVAL_MIN.get();
            stormGeodeIntervalMax=STORM_GEODE_INTERVAL_MAX.get();
            stormSphereIntervalMax=STORM_SPHERE_INTERVAL_MAX.get();
            stormGeodeChance=STORM_GEODE_CHANCE.get();
            stormSphereChance=STORM_SPHERE_CHANCE.get();
            stormGeodeCraterRadius = STORM_CRATER_RADIUS.get();
            stormGeodeFragmentLimit = STORM_FRAGMENT_LIMIT.get();
            stormBlastDropSamples=STORM_BLAST_DROP_SAMPLES.get();
            stormRingBeamDamage=STORM_RING_BEAM_DAMAGE.get();
            stormWaveDamage = STORM_WAVE_DAMAGE.get();
            stormWaveRange = STORM_WAVE_RANGE.get();
            stormChaseY = STORM_CHASE_Y.get();
            cypherMaxMedia = CYPHER_MAX_MEDIA.get();
            trinketMaxMedia = TRINKET_MAX_MEDIA.get();
            artifactMaxMedia = ARTIFACT_MAX_MEDIA.get();
            batteryMaxMedia = BATTERY_MAX_MEDIA.get();
            batteryAnimaCapacityRatio = BATTERY_ANIMA_CAPACITY_RATIO.get();
            partitionMovementExemptEntities = List.copyOf(PARTITION_MOVEMENT_EXEMPT.get());
            ysmApplyCrystalUnits = YSM_APPLY_CRYSTALS.get();
            ysmExportCrystalUnits = YSM_EXPORT_CRYSTALS.get();
            refreshHexJitSettings();
        }
    }

    public static void refreshHexJitSettings() {
        hexJitMode = ExperimentalStartup.settings().hexJitMode();
        hexTrickMaxDepth = HEX_TRICK_MAX_DEPTH.get();
        hexJitThreshold = HEX_JIT_THRESHOLD.get();
        hexJitMaxUnits = HEX_JIT_MAX_UNITS.get();
        hexJitByteBudget = (long) HEX_JIT_BYTE_BUDGET_MIB.get() << 20;
        hexJitCompileActions = HEX_JIT_COMPILE_ACTIONS.get();
        hexJitSkipObservers = HEX_JIT_SKIP_OBSERVERS.get();
        hexJitCoalesceDecorations = HEX_JIT_COALESCE_DECORATIONS.get();
        hexJitCoalesceStaffSounds = HEX_JIT_COALESCE_STAFF_SOUNDS.get();
        hexJitBatchAddMotion = HEX_JIT_BATCH_ADD_MOTION.get();
        hexJitFastAddMotionArguments = HEX_JIT_FAST_ADD_MOTION_ARGUMENTS.get();
        hexJitMemoAddMotionNormalization = HEX_JIT_MEMO_ADD_MOTION_NORMALIZATION.get();
        hexJitFastTickAction = HEX_JIT_FAST_TICK_ACTION.get();
        hexJitCombineTickSideEffects = HEX_JIT_COMBINE_TICK_SIDE_EFFECTS.get();
        hexJitCacheMaxOpCount = HEX_JIT_CACHE_MAX_OP_COUNT.get();
        hexJitReuseTickUserData = HEX_JIT_REUSE_TICK_USER_DATA.get();
        hexJitBatchTickCounterWrites = HEX_JIT_BATCH_TICK_COUNTER_WRITES.get();
        hexJitLoopFastTickCounter = HEX_JIT_LOOP_FAST_TICK_COUNTER.get();
        hexJitCacheTickStackPop = HEX_JIT_CACHE_TICK_STACK_POP.get();
        hexJitReuseTickMediaScan = HEX_JIT_REUSE_TICK_MEDIA_SCAN.get();
        hexJitFastHexOPMediaPool = HEX_JIT_FAST_HEXOP_MEDIA_POOL.get();
        hexJitBatchTickPersonalMediaWrites = HEX_JIT_BATCH_TICK_PERSONAL_MEDIA_WRITES.get();
        hexJitCacheTickMediaHolder = HEX_JIT_CACHE_TICK_MEDIA_HOLDER.get();
        hexJitCacheTickMediaAvailability = HEX_JIT_CACHE_TICK_MEDIA_AVAILABILITY.get();
        hexJitDirectTickMediaPreflight = HEX_JIT_DIRECT_TICK_MEDIA_PREFLIGHT.get();
        hexJitDirectTickMediaExtraction = HEX_JIT_DIRECT_TICK_MEDIA_EXTRACTION.get();
        hexJitCacheTickChunk = HEX_JIT_CACHE_TICK_CHUNK.get();
        hexJitCacheTickRangeCheck = HEX_JIT_CACHE_TICK_RANGE_CHECK.get();
        hexJitCacheTickBlockEligibility = HEX_JIT_CACHE_TICK_BLOCK_ELIGIBILITY.get();
        hexJitCacheBuddingAmethystState = HEX_JIT_CACHE_BUDDING_AMETHYST_STATE.get();
        hexJitLoopSpecialization = HEX_JIT_LOOP_SPECIALIZATION.get();
        hexJitLoopTickDispatch = HEX_JIT_LOOP_TICK_DISPATCH.get();
        hexJitLoopTickBatch = HEX_JIT_LOOP_TICK_BATCH.get();
        hexJitCollectMetrics = HEX_JIT_COLLECT_METRICS.get();
        hexJitCoalesceEvalSounds = HEX_JIT_COALESCE_EVAL_SOUNDS.get();
        hexJitSkipEmptyPostExecution = HEX_JIT_SKIP_EMPTY_POST_EXECUTION.get();
        hexJitFastSpendMediaTrigger = HEX_JIT_FAST_SPEND_MEDIA_TRIGGER.get();
        hexJitCacheActionResourceKeys = HEX_JIT_CACHE_ACTION_RESOURCE_KEYS.get();
        hexJitCacheActionTagMembership = HEX_JIT_CACHE_ACTION_TAG_MEMBERSHIP.get();
        hexJitCacheActionPrechecks = HEX_JIT_CACHE_ACTION_PRECHECKS.get();
        hexJitFastStackValidation = HEX_JIT_FAST_STACK_VALIDATION.get();
        hexJitCacheStackMetrics = HEX_JIT_CACHE_STACK_METRICS.get();
        hexJitCacheStackValidationResults = HEX_JIT_CACHE_STACK_VALIDATION_RESULTS.get();
        hexJitReuseFrameTail = HEX_JIT_REUSE_FRAME_TAIL.get();
        hexJitFastSpecialHandlerMath = HEX_JIT_FAST_SPECIAL_HANDLER_MATH.get();
        hexJitFastSpecialHandlerLookup = HEX_JIT_FAST_SPECIAL_HANDLER_LOOKUP.get();
        hexJitFastNumberLiterals = HEX_JIT_FAST_NUMBER_LITERALS.get();
        hexJitCacheNormalPatternLookup = HEX_JIT_CACHE_NORMAL_PATTERN_LOOKUP.get();
        hexJitCachePerWorldPatternLookup = HEX_JIT_CACHE_PER_WORLD_PATTERN_LOOKUP.get();
    }

    public static long packageMainThreadBudgetNanos() {
        return Math.round(packageMainThreadBudgetMs * 1_000_000.0);
    }
}
