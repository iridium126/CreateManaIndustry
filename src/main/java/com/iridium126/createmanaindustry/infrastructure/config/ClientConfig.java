package com.iridium126.createmanaindustry.infrastructure.config;

import com.iridium126.createmanaindustry.CreateManaIndustry;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client-only rendering and spell drawing config ({@code createmanaindustry-client.toml}).
 * <p>
 * Local rendering/resource choices; gameplay authority belongs to ServerConfig.
 * Legacy configuration keys are intentionally not migrated during development.
 */
@EventBusSubscriber(modid = CreateManaIndustry.MODID)
public final class ClientConfig {

    // ---- defaults (single source for the spec and the runtime fields) ------

    public static final boolean DEFAULT_CLIENT_PACKAGES = false;
    public static final double DEFAULT_MIST_GLOW_STRENGTH = 0.5;
    public static final boolean DEFAULT_MIST_DEBUG_SHADOW = false;
    public static final boolean DEFAULT_PARTICLE_ENABLED = true;
    public static final int DEFAULT_PARTICLE_MAX_COUNT = 2_000_000;
    public static final double DEFAULT_PARTICLE_BUDGET_MS = 15.0;
    public static final boolean DEFAULT_PARTICLE_AUTO_THROTTLE = true;
    public static final int DEFAULT_PARTICLE_FADE_DISTANCE = 96;
    public static final boolean DEFAULT_MANA_BEAM_CORE_NEAR_FADE = true;
    public static final boolean DEFAULT_STORM_GEODE_IMPACT_ENABLED = true;
    public static final boolean DEFAULT_STORM_GEODE_LAUNCH_ENABLED = true;
    public static final GeodeImpactQuality DEFAULT_STORM_GEODE_IMPACT_QUALITY = GeodeImpactQuality.MED;
    public static final boolean DEFAULT_SHADER_PACK_INTEGRATION = true;
    public static final boolean DEFAULT_PARTICLE_RECEIVE_SHADOWS = true;
    public static final int DEFAULT_ALLAY_FEATHER_RATE = 1000;
    public static final int DEFAULT_ALLAY_GOLD_RATE = 2000;
    public static final int DEFAULT_STORM_LOD_1_DISTANCE = 1024;
    public static final int DEFAULT_STORM_LOD_DISTANCE = 4096;
    public static final boolean DEFAULT_STORM_VARIABLE_RATE_SHADING = false;
    public static final ModelWingSegments DEFAULT_WING_SEGMENTS = ModelWingSegments.SPLIT;
    public static final boolean DEFAULT_HEX_PARTICLE_REDIRECT = true;
    public static final boolean DEFAULT_HEX_PATTERN_REDIRECT = true;
    public static final int DEFAULT_HEX_PATTERN_GPU_BUDGET_MIB = 16;
    public static final double DEFAULT_PACKAGE_MAIN_THREAD_BUDGET_MS = 10.0;
    public static final int DEFAULT_PACKAGE_COLLISION_MAX_SECTIONS = 256;
    public static final double DEFAULT_GRID_SNAP_THRESHOLD = 0.75;
    public static final int DEFAULT_PARTITION_MAX_PARTICLES = 131072;
    public static final int DEFAULT_SAME_FATE_MAX_PARTICLES = 131072;
    public static final boolean DEFAULT_ALLVR_LOD = true;
    public static final boolean DEFAULT_RIFT_SKY_CLIPPING = true;
    public static final XessFgSurfaceMode DEFAULT_XESS_FG_SURFACE = XessFgSurfaceMode.BORDERLESS_CHILD;

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    // Definition order matches the generated TOML and the configuration screen.
    private static ModConfigSpec.DoubleValue MIST_GLOW_STRENGTH;
    private static ModConfigSpec.DoubleValue MIST_TYNDALL_STRENGTH;
    private static ModConfigSpec.BooleanValue MIST_DEBUG_SHADOW;
    private static ModConfigSpec.BooleanValue ALLVR_LOD;
    private static ModConfigSpec.BooleanValue PARTICLE_ENABLED, PARTICLE_AUTO_THROTTLE, PARTICLE_SHADER_PACK_INTEGRATION;
    private static ModConfigSpec.IntValue PARTICLE_MAX_COUNT, PARTICLE_FADE_DISTANCE;
    private static ModConfigSpec.BooleanValue PARTICLE_MANA_BEAM_CORE_NEAR_FADE;
    private static ModConfigSpec.DoubleValue PARTICLE_BUDGET_MS;
    private static ModConfigSpec.IntValue PARTITION_MAX_PARTICLES, SAME_FATE_MAX_PARTICLES;
    private static ModConfigSpec.BooleanValue MODEL_SHADOW_CASTING;
    private static ModConfigSpec.BooleanValue STORM_VARIABLE_RATE_SHADING;
    private static ModConfigSpec.EnumValue<ModelWingSegments> WING_SEGMENTS;
    private static ModConfigSpec.EnumValue<StormSimulationBackend> STORM_BACKEND;
    private static ModConfigSpec.ConfigValue<String> STORM_GPU;
    private static final ModConfigSpec.BooleanValue XESS_FG_ENABLED, XESS_FG_CAMERA_WARP;
    public static final java.util.List<Integer> XESS_FG_MULTIPLIERS = java.util.List.of(2, 3, 4);
    private static final ModConfigSpec.IntValue XESS_FG_MULTIPLIER;
    private static final ModConfigSpec.ConfigValue<String> XESS_FG_GPU;
    private static final ModConfigSpec.ConfigValue<String> XESS_FG_TRANSPORT;
    private static final ModConfigSpec.ConfigValue<String> XESS_FG_SURFACE;
    private static final ModConfigSpec.BooleanValue DLSS_ENABLED;
    private static final ModConfigSpec.DoubleValue DLSS_RENDER_SCALE;
    private static final double DEFAULT_DLSS_RENDER_SCALE = 0.75;
    private static ModConfigSpec.BooleanValue PARTICLE_RECEIVE_SHADOWS;
    private static ModConfigSpec.IntValue ALLAY_FEATHER_RATE, ALLAY_GOLD_RATE, STORM_LOD_1_DISTANCE, STORM_LOD_DISTANCE;
    private static ModConfigSpec.BooleanValue PARTICLE_HEX_REDIRECT, PARTICLE_HEX_PATTERN_REDIRECT;
    private static ModConfigSpec.IntValue HEX_PATTERN_GPU_BUDGET;
    private static ModConfigSpec.DoubleValue PACKAGE_MAIN_THREAD_BUDGET_MS;
    private static ModConfigSpec.IntValue PACKAGE_COLLISION_MAX_SECTIONS;
    private static ModConfigSpec.DoubleValue GRID_SNAP_THRESHOLD;
    private static ModConfigSpec.BooleanValue RIFT_SKY_CLIPPING;
    private static ModConfigSpec.EnumValue<RiftCulling> RIFT_CULLING;
    private static ModConfigSpec.BooleanValue STORM_GEODE_IMPACT_ENABLED;
    private static ModConfigSpec.BooleanValue STORM_GEODE_LAUNCH_ENABLED;
    private static ModConfigSpec.EnumValue<GeodeImpactQuality> STORM_GEODE_IMPACT_QUALITY;

    static {
        BUILDER.comment("Volumetric mist and far-terrain rendering options.").push("rendering");
        MIST_GLOW_STRENGTH = BUILDER
                .comment("Global multiplier for mist glow.")
                .defineInRange("mistGlowStrength", DEFAULT_MIST_GLOW_STRENGTH, 0.0, 100.0);
        MIST_TYNDALL_STRENGTH = BUILDER
                .comment("Sun shafts in volumetric mist with compatible Iris shadows. Set to 0 to skip shadow sampling.")
                .defineInRange("mistTyndallStrength", 1.0, 0.0, 2.0);
        MIST_DEBUG_SHADOW = BUILDER
                .comment("Color mist by the Tyndall shadow sample (green = lit, red = occluded). Requires the shaderpack (Iris) mist path; the native mist shader has no shadow sampling.")
                .define("mistDebugShadow", DEFAULT_MIST_DEBUG_SHADOW);
        ALLVR_LOD = BUILDER
                .comment("Enable far-terrain LOD rendering for the Allay dimension.")
                .define("lod", DEFAULT_ALLVR_LOD);
        BUILDER.pop();

        BUILDER.push("dlss");
        DLSS_ENABLED = BUILDER.comment("Enable NVIDIA DLSS Super Resolution on supported Windows RTX GPUs. Can be combined with XeSS Frame Generation.")
                .translation("createmanaindustry.configuration.dlss.enabled").define("enabled", false);
        DLSS_RENDER_SCALE = BUILDER.comment("Scene render scale per axis. Lower values raise frame rate; 1.0 renders at native resolution (DLAA). The GUI stays at full resolution. Takes effect immediately.")
                .translation("createmanaindustry.configuration.dlss.renderScale")
                .defineInRange("renderScale", DEFAULT_DLSS_RENDER_SCALE, 0.50, 1.0);
        BUILDER.pop();

        BUILDER.push("xessFg");
        XESS_FG_ENABLED = BUILDER.comment("Generate intermediate frames between real frames to raise the displayed frame rate. Requires Windows and a supported Intel GPU. Takes effect immediately.")
                .translation("createmanaindustry.configuration.xessFg.enabled")
                .define("enabled", false);
        XESS_FG_CAMERA_WARP = BUILDER.comment("Experimental late first-person rotation. Requires raw mouse input. Reopen the XeSS-FG session to apply.")
                .translation("createmanaindustry.configuration.xessFg.cameraWarp")
                .define("cameraWarp", false);
        XESS_FG_MULTIPLIER = BUILDER.comment("Frame generation multiplier: 2x, 3x, or 4x. Restart the game to apply.")
                .translation("createmanaindustry.configuration.xessFg.multiplier")
                .defineInRange("multiplier", 2, XESS_FG_MULTIPLIERS.getFirst(),
                        XESS_FG_MULTIPLIERS.getLast());
        XESS_FG_GPU = BUILDER.comment("GPU used for frame generation. auto prefers an Intel Arc GPU; a PnP device ID with an optional |model label selects a specific device. Restart the game to apply.")
                .translation("createmanaindustry.configuration.xessFg.gpu")
                .define("gpu", XessFgGpu.AUTO, XessFgGpu::valid);
        XESS_FG_TRANSPORT = BUILDER.comment("Format used to transfer frames between the rendering and frame generation GPUs: rgba8, rgb24, or ycbcr422. Restart the game to apply.")
                .translation("createmanaindustry.configuration.xessFg.transport")
                .define("transport", XessFgTransportMode.RGB24.value(), XessFgTransportMode::valid);
        XESS_FG_SURFACE = BUILDER.comment("How the game is presented in fullscreen: child, borderless_child, or borderless_popup. Takes effect immediately; press F11 again if already fullscreen.")
                .translation("createmanaindustry.configuration.xessFg.surface")
                .define("surface", DEFAULT_XESS_FG_SURFACE.value(), XessFgSurfaceMode::valid);
        BUILDER.pop();

        BUILDER.comment("Shared GPU particle engine: capacity, frame budget, fade distance and shader integration.").push("particles");
        PARTICLE_ENABLED = BUILDER
                .comment("Master switch for GPU particles.")
                .define("enabled", DEFAULT_PARTICLE_ENABLED);
        PARTICLE_MAX_COUNT = BUILDER
                .comment("Maximum live particles allocated by the shared GPU pool.")
                .defineInRange("maxParticles", DEFAULT_PARTICLE_MAX_COUNT, 1_000, 4_000_000);
        PARTICLE_BUDGET_MS = BUILDER
                .comment("Frame-time budget (ms) for particle work.")
                .defineInRange("frameBudgetMs", DEFAULT_PARTICLE_BUDGET_MS, 1.0, 50.0);
        PARTICLE_AUTO_THROTTLE = BUILDER
                .comment("Reduce emission automatically when the frame budget is exceeded.")
                .define("autoThrottle", DEFAULT_PARTICLE_AUTO_THROTTLE);
        PARTICLE_FADE_DISTANCE = BUILDER
                .comment("Distance in blocks where ALPHA/ADDITIVE particles start fading; MODEL/OPAQUE particles vanish as whole instances 24 blocks farther.")
                .defineInRange("fadeDistance", DEFAULT_PARTICLE_FADE_DISTANCE, 16, 256);
        PARTICLE_MANA_BEAM_CORE_NEAR_FADE = BUILDER
                .comment("Fade the Mana Beam core out within 3 blocks of the camera so it does not block the view.")
                .define("manaBeamCoreNearFade", DEFAULT_MANA_BEAM_CORE_NEAR_FADE);
        PARTICLE_SHADER_PACK_INTEGRATION = BUILDER
                .comment("Enable shader pack integration for model particles.")
                .define("shaderPackIntegration", DEFAULT_SHADER_PACK_INTEGRATION);
        PARTICLE_RECEIVE_SHADOWS = BUILDER.comment("Receive native shader-pack shadows on particles.")
                .define("receiveShadows", DEFAULT_PARTICLE_RECEIVE_SHADOWS);
        PARTITION_MAX_PARTICLES = BUILDER.comment("Maximum Partition membrane/edge samples within the shared GPU pool; 0 disables samples.")
                .defineInRange("partitionMaxParticles", DEFAULT_PARTITION_MAX_PARTICLES, 0, 1048576);
        SAME_FATE_MAX_PARTICLES = BUILDER.comment("Maximum Shared Fate ribbon, star and dissolution records within the shared GPU pool.")
                .defineInRange("sameFateMaxParticles", DEFAULT_SAME_FATE_MAX_PARTICLES, 256, 1048576);
        BUILDER.pop();

        BUILDER.comment("Allay Storm visuals and client simulation.").push("allayStorm");
        STORM_BACKEND = BUILDER.comment("AUTO prefers OptiX, then DXR, with OpenGL fallback. DXR and OPTIX retain the last frame on failure.")
                .defineEnum("simulationBackend", StormSimulationBackend.AUTO);
        STORM_GPU = BUILDER.comment("Use minecraft or a PnP device ID with an optional |model label. OPENGL follows Minecraft.")
                .define("simulationGpu", StormSimulationGpu.DEFAULT_VALUE, StormSimulationGpu::valid);
        MODEL_SHADOW_CASTING = BUILDER.comment("Cast MODEL particle shadows through the Iris shadow pass.")
                .define("shaderPackShadowCasting", true);
        STORM_VARIABLE_RATE_SHADING = BUILDER.comment("Shade the MODEL cutout and held-item draws once per 2x2 pixels through GL_NV_shading_rate_image; the ghost draw keeps full resolution. Applies to every MODEL particle in those draws, not only Allay Storm members. Requires an NVIDIA GPU with that extension; ignored everywhere else, and suppressed while object motion capture is active or a shader pack's entity shader writes fragment depth.")
                .define("variableRateShading", DEFAULT_STORM_VARIABLE_RATE_SHADING);
        WING_SEGMENTS = BUILDER.comment("Which index segment the allay wing geometry is baked into. Read once when the MODEL geometry is baked at startup, so a change requires restarting the game. GHOST keeps both wings whole in the blended ghost segment; SPLIT cuts each wing at v=24 so the opaque bar joins the cutout segment (nearest-first order and early-Z under shader packs) and the translucent tail stays in the ghost segment; CUTOUT puts both wings whole into the cutout segment.")
                .gameRestart().defineEnum("wingSegments", DEFAULT_WING_SEGMENTS);
        ALLAY_FEATHER_RATE = BUILDER.comment("Target total feathers per second over the whole 2R field at storm radius 32, scaled by (R/32)^2. Spawn points are sampled uniformly across the 2R disk and accepted with weight 1 inside R and (2R - d)/R out to 2R, so density falls off linearly from R to 2R. 0 stops new feathers; existing ones finish their lifetime.")
                .defineInRange("allayFeatherMaxSpawnPerSecond",DEFAULT_ALLAY_FEATHER_RATE,0,2000);
        ALLAY_GOLD_RATE = BUILDER.comment("Target total gold particles per second over the whole 2R field at storm radius 32, scaled by (R/32)^2. Uses the same radial weight as feathers. 0 stops new particles.")
                .defineInRange("allayGoldMaxSpawnPerSecond",DEFAULT_ALLAY_GOLD_RATE,0,4000);
        STORM_LOD_1_DISTANCE = BUILDER.comment("Distance in blocks where opaque body LOD ends and billboard LOD begins.").defineInRange("stormLod1Distance",DEFAULT_STORM_LOD_1_DISTANCE,120,8192);
        STORM_LOD_DISTANCE = BUILDER.comment("Distant display/subscription limit in blocks, capped by the server's stormLodMaxDistance. 0 disables distant members.").defineInRange("stormLodDistance",DEFAULT_STORM_LOD_DISTANCE,0,8192);
        RIFT_SKY_CLIPPING=BUILDER.comment("Clip target sky to the current portal; sky history and lighting may differ.").define("riftSkyClipping",DEFAULT_RIFT_SKY_CLIPPING);
        RIFT_CULLING=BUILDER.comment("NONE, FRUSTUM, FRUSTUM_DEPTH. Unqualified depth falls back to frustum. Combat continues.").defineEnum("riftCulling",RiftCulling.FRUSTUM_DEPTH);
        STORM_GEODE_LAUNCH_ENABLED = BUILDER
                .comment("Render the plasma sheath, wake and glowing ablation products of airborne storm geodes.")
                .define("geodeLaunchEnabled", DEFAULT_STORM_GEODE_LAUNCH_ENABLED);
        STORM_GEODE_IMPACT_ENABLED = BUILDER
                .comment("Render storm geode breakup, the expanding fireball or steam, hot fragments and rolling dust.")
                .define("geodeImpactEnabled", DEFAULT_STORM_GEODE_IMPACT_ENABLED);
        STORM_GEODE_IMPACT_QUALITY = BUILDER
                .comment("Gas simulation and raymarch quality for storm geode launches and impacts. Default MED.")
                .defineEnum("geodeImpactQuality", DEFAULT_STORM_GEODE_IMPACT_QUALITY);
        BUILDER.pop();

        BUILDER.comment("Hexcasting GPU rendering.").push("hexcasting");
        PARTICLE_HEX_REDIRECT = BUILDER
                .comment("Redirect Hexcasting conjure particles and sprays to GPU engine.")
                .define("hexParticleRedirect", DEFAULT_HEX_PARTICLE_REDIRECT);
        PARTICLE_HEX_PATTERN_REDIRECT = BUILDER.comment("Render Hexcasting world/shadow/player-preview and spellcasting UI patterns with the shared GPU backend.").define("hexPatternRedirect", DEFAULT_HEX_PATTERN_REDIRECT);
        HEX_PATTERN_GPU_BUDGET = BUILDER.comment("Maximum Hex-specific GPU buffer allocation, including geometry, commands and in-flight parameter banks, in MiB. Overflow preserves native rendering.")
                .defineInRange("hexPatternGpuBudgetMiB", DEFAULT_HEX_PATTERN_GPU_BUDGET_MIB, 1, 256);
        BUILDER.pop();

        BUILDER.comment("Experimental client features and startup switches. Startup switches are read before any config is loaded; changing one requires restarting the game.").push("experimental");
        // The runtime value is read from the raw TOML by ExperimentalStartup before Mixins load;
        // this entry only writes the file. ClientConfigScreen renders it read-only, because an
        // in-game edit could not affect the running process before the game restarts.
        BUILDER.comment("Enable client GPU package simulation and its Mixins. Requires a participating server and compatible GPU resources.")
                .gameRestart().define("clientPackages", DEFAULT_CLIENT_PACKAGES);

        BUILDER.pop();

        BUILDER.comment("Create package GPU resources.").push("packages");
        PACKAGE_MAIN_THREAD_BUDGET_MS = BUILDER
                .comment("Soft client-frame allowance shared by geometry capture and atlas upload, in milliseconds. Capture reserves half for upload; force/world reads and solver submission are measured separately.")
                .defineInRange("packageMainThreadBudgetMs", DEFAULT_PACKAGE_MAIN_THREAD_BUDGET_MS, 0.25, 50.0);
        PACKAGE_COLLISION_MAX_SECTIONS = BUILDER
                .comment("Maximum resident GPU package collision sections for this client. Independent of other players; changes apply on re-entering the world. Clamped to the device SSBO limit; light capacity is separate.")
                .defineInRange("packageCollisionMaxSections", DEFAULT_PACKAGE_COLLISION_MAX_SECTIONS, 1, 1024);
        BUILDER.pop();

        BUILDER.comment("Great-trick spell drawing options.").push("greatTricks");
        GRID_SNAP_THRESHOLD = BUILDER
                .comment("Fraction of one grid spacing to travel before snapping to the next dot. Capture radius is (1 - value) times grid spacing; 0.75 leaves the final 25%. 点阵吸附阈值：默认走过点间距的 75% 才吸附，捕获半径为剩余的 25%。")
                .defineInRange("gridSnapThreshold", DEFAULT_GRID_SNAP_THRESHOLD, 0.0, 1.0);
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    public static double mistGlowStrength = DEFAULT_MIST_GLOW_STRENGTH;
    public static double mistTyndallStrength = 1.0;
    public static boolean mistDebugShadow = DEFAULT_MIST_DEBUG_SHADOW;
    public static boolean allvrLod = DEFAULT_ALLVR_LOD;
    public static boolean particleEnabled = DEFAULT_PARTICLE_ENABLED;
    public static boolean stormGeodeImpactEnabled = DEFAULT_STORM_GEODE_IMPACT_ENABLED;
    public static boolean stormGeodeLaunchEnabled = DEFAULT_STORM_GEODE_LAUNCH_ENABLED;
    public static GeodeImpactQuality stormGeodeImpactQuality = DEFAULT_STORM_GEODE_IMPACT_QUALITY;
    public static int particleMaxCount = DEFAULT_PARTICLE_MAX_COUNT;
    public static double particleBudgetMs = DEFAULT_PARTICLE_BUDGET_MS;
    public static boolean particleAutoThrottle = DEFAULT_PARTICLE_AUTO_THROTTLE;
    public static int particleFadeDistance = DEFAULT_PARTICLE_FADE_DISTANCE;
    public static boolean manaBeamCoreNearFade = DEFAULT_MANA_BEAM_CORE_NEAR_FADE;
    public static boolean shaderPackIntegration = DEFAULT_SHADER_PACK_INTEGRATION;
    public static boolean modelShadowCasting = true;
    public static boolean stormVariableRateShading = DEFAULT_STORM_VARIABLE_RATE_SHADING;
    public static ModelWingSegments wingSegments = DEFAULT_WING_SEGMENTS;
    public record StormSimulation(StormSimulationBackend backend, StormSimulationGpu gpu) {}
    public static volatile StormSimulation stormSimulation = new StormSimulation(
            StormSimulationBackend.AUTO, StormSimulationGpu.FOLLOW_MINECRAFT);
    public record XessFg(boolean enabled, XessFgGpu gpu, XessFgTransportMode transport, XessFgSurfaceMode surface, int multiplier) {}
    private static volatile XessFg xessFg = new XessFg(false, XessFgGpu.parse(XessFgGpu.AUTO), XessFgTransportMode.RGB24,
            DEFAULT_XESS_FG_SURFACE, 2);

    public static boolean cameraWarp() {
        return XESS_FG_CAMERA_WARP.get();
    }

    public static XessFg xessFg() {
        return xessFg;
    }

    public record Dlss(boolean enabled, double renderScale) {}
    private static volatile Dlss dlss = new Dlss(false, DEFAULT_DLSS_RENDER_SCALE);

    public static Dlss dlss() {
        return dlss;
    }
    public static volatile boolean particleReceiveShadows = DEFAULT_PARTICLE_RECEIVE_SHADOWS;
    public static int allayFeatherMaxSpawnPerSecond = DEFAULT_ALLAY_FEATHER_RATE, allayGoldMaxSpawnPerSecond = DEFAULT_ALLAY_GOLD_RATE;
    public static int stormLod1Distance = DEFAULT_STORM_LOD_1_DISTANCE, stormLodDistance = DEFAULT_STORM_LOD_DISTANCE;
    public static boolean hexParticleRedirect = DEFAULT_HEX_PARTICLE_REDIRECT, hexPatternRedirect = DEFAULT_HEX_PATTERN_REDIRECT;
    public static int hexPatternGpuBudgetMiB = DEFAULT_HEX_PATTERN_GPU_BUDGET_MIB;
    public static boolean packageGpuAuthority = DEFAULT_CLIENT_PACKAGES;
    public static double packageMainThreadBudgetMs = DEFAULT_PACKAGE_MAIN_THREAD_BUDGET_MS;
    public static int packageCollisionMaxSections = DEFAULT_PACKAGE_COLLISION_MAX_SECTIONS;
    public static double gridSnapThreshold = DEFAULT_GRID_SNAP_THRESHOLD;
    public static int partitionMaxParticles = DEFAULT_PARTITION_MAX_PARTICLES, sameFateMaxParticles = DEFAULT_SAME_FATE_MAX_PARTICLES;
    public static boolean riftSkyClipping = DEFAULT_RIFT_SKY_CLIPPING;
    public static RiftCulling riftCulling=RiftCulling.FRUSTUM_DEPTH;

    private ClientConfig() {}

    @SubscribeEvent
    static void onLoad(ModConfigEvent event) {
        if (event.getConfig().getSpec() == SPEC
                && (event instanceof ModConfigEvent.Loading || event instanceof ModConfigEvent.Reloading)) {
            dlss = new Dlss(DLSS_ENABLED.get(), DLSS_RENDER_SCALE.get());
            xessFg = new XessFg(XESS_FG_ENABLED.get(), XessFgGpu.parse(XESS_FG_GPU.get()),
                    XessFgTransportMode.parse(XESS_FG_TRANSPORT.get()), XessFgSurfaceMode.parse(XESS_FG_SURFACE.get()),
                    XESS_FG_MULTIPLIER.get());
            allvrLod = ALLVR_LOD.get();
            mistGlowStrength = MIST_GLOW_STRENGTH.get();
            mistTyndallStrength = MIST_TYNDALL_STRENGTH.get();
            mistDebugShadow = MIST_DEBUG_SHADOW.get();
            particleEnabled = PARTICLE_ENABLED.get();
            stormGeodeImpactEnabled = STORM_GEODE_IMPACT_ENABLED.get();
            stormGeodeLaunchEnabled = STORM_GEODE_LAUNCH_ENABLED.get();
            stormGeodeImpactQuality = STORM_GEODE_IMPACT_QUALITY.get();
            particleMaxCount = PARTICLE_MAX_COUNT.get();
            particleBudgetMs = PARTICLE_BUDGET_MS.get();
            particleAutoThrottle = PARTICLE_AUTO_THROTTLE.get();
            particleFadeDistance = PARTICLE_FADE_DISTANCE.get();
            manaBeamCoreNearFade = PARTICLE_MANA_BEAM_CORE_NEAR_FADE.get();
            shaderPackIntegration = PARTICLE_SHADER_PACK_INTEGRATION.get();
            partitionMaxParticles = PARTITION_MAX_PARTICLES.get();
            sameFateMaxParticles = SAME_FATE_MAX_PARTICLES.get();
            modelShadowCasting = MODEL_SHADOW_CASTING.get();
            stormVariableRateShading = STORM_VARIABLE_RATE_SHADING.get();
            wingSegments = WING_SEGMENTS.get();
            stormSimulation = new StormSimulation(STORM_BACKEND.get(), StormSimulationGpu.parse(STORM_GPU.get()));
                particleReceiveShadows = PARTICLE_RECEIVE_SHADOWS.get();
            allayFeatherMaxSpawnPerSecond = ALLAY_FEATHER_RATE.get();
            allayGoldMaxSpawnPerSecond = ALLAY_GOLD_RATE.get();
            stormLod1Distance = STORM_LOD_1_DISTANCE.get();
            stormLodDistance = STORM_LOD_DISTANCE.get();
            hexParticleRedirect = PARTICLE_HEX_REDIRECT.get();
            hexPatternRedirect = PARTICLE_HEX_PATTERN_REDIRECT.get();
            hexPatternGpuBudgetMiB = HEX_PATTERN_GPU_BUDGET.get();
            packageGpuAuthority = ExperimentalStartup.settings().clientPackages();
            packageMainThreadBudgetMs = PACKAGE_MAIN_THREAD_BUDGET_MS.get();
            packageCollisionMaxSections = PACKAGE_COLLISION_MAX_SECTIONS.get();
            gridSnapThreshold = GRID_SNAP_THRESHOLD.get();
            riftSkyClipping=RIFT_SKY_CLIPPING.get();riftCulling=RIFT_CULLING.get();
        }
    }

    public static long packageMainThreadBudgetNanos() {
        return Math.round(packageMainThreadBudgetMs * 1_000_000.0);
    }
}
