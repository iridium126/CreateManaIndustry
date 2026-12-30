package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Single declaration table for shader-pack option keys consumed by runtime adapters. */
public final class PackOptionBindings {
    private PackOptionBindings() {}

    public static final PackOptionBinding ALPHA_BLEND=new PackOptionBinding("ALPHA_BLEND",PackOptionBinding.Kind.NUMBER,"0","BSL scene encoding: 0 = power 2.2, 1 = linear",ShaderPackFamily.BSL);
    public static final PackOptionBinding EXPOSURE_VALUE=new PackOptionBinding("EXPOSURE_VALUE",PackOptionBinding.Kind.NUMBER,"0","Sundial HDR exposure offset",ShaderPackFamily.SUNDIAL_LITE);
    public static final PackOptionBinding SUNRISE_ROTATION=new PackOptionBinding("SUNRISE_ROTATION",PackOptionBinding.Kind.NUMBER,"0","IterationRP shadow sunrise yaw in degrees",ShaderPackFamily.ITERATION_RP);
    public static final PackOptionBinding VFOG_STAINED=new PackOptionBinding("VFOG_STAINED",PackOptionBinding.Kind.BOOLEAN,"false","IterationRP stained volumetric fog",ShaderPackFamily.ITERATION_RP);
    public static final PackOptionBinding TRANSLUCENT_COLORED_SHADOWS=new PackOptionBinding("TRANSLUCENT_COLORED_SHADOWS",PackOptionBinding.Kind.BOOLEAN,"false","Bliss translucent colored shadow transmission",ShaderPackFamily.BLISS);
    public static final PackOptionBinding DISTANT_HORIZONS_SHADOWMAP=new PackOptionBinding("DISTANT_HORIZONS_SHADOWMAP",PackOptionBinding.Kind.BOOLEAN,"false","Bliss option that disables xy shadow distortion",ShaderPackFamily.BLISS);
    public static final PackOptionBinding SHADOW_MAP_BIAS=new PackOptionBinding("SHADOW_MAP_BIAS",PackOptionBinding.Kind.NUMBER,"0.9","iterationT shadow distortion slider",ShaderPackFamily.ITERATION);

    public static final PackOptionBinding TAA=new PackOptionBinding("TAA",PackOptionBinding.Kind.BOOLEAN,"true","Temporal anti-aliasing enabled",null);
    public static final PackOptionBinding SCREENSHOT_MODE=new PackOptionBinding("SCREENSHOT_MODE",PackOptionBinding.Kind.BOOLEAN,"false","Pack screenshot mode disables motion capture",null);
    public static final PackOptionBinding TAA_UPSCALING=new PackOptionBinding("TAA_UPSCALING",PackOptionBinding.Kind.BOOLEAN,"false","Bliss temporal upscaling enabled",null);
    public static final PackOptionBinding SCALE_FACTOR=new PackOptionBinding("SCALE_FACTOR",PackOptionBinding.Kind.NUMBER,"0.75","Bliss TAA upscaling render scale",null);
    public static final PackOptionBinding TAA_MODE=new PackOptionBinding("TAA_MODE",PackOptionBinding.Kind.NUMBER,"0","BSL TAA mode selector",null);
    public static final PackOptionBinding TAA_JITTER=new PackOptionBinding("TAA_JITTER",PackOptionBinding.Kind.NUMBER,"1","Complementary TAA jitter weight",null);
    public static final PackOptionBinding UNDERWATER_DISTORTION=new PackOptionBinding("UNDERWATER_DISTORTION",PackOptionBinding.Kind.BOOLEAN,"true","Underwater refraction warp enabled",null);
    public static final PackOptionBinding WATER_REFRACTION_INTENSITY=new PackOptionBinding("WATER_REFRACTION_INTENSITY",PackOptionBinding.Kind.NUMBER,"2","Complementary water refraction strength",null);
    public static final PackOptionBinding SR_ENABLE=new PackOptionBinding("SR_ENABLE",PackOptionBinding.Kind.NUMBER,"0","External super-resolution bridge enabled",null);
    public static final PackOptionBinding RENDERING_MODE=new PackOptionBinding("RENDERING_MODE",PackOptionBinding.Kind.BOOLEAN,"false","IterationRP alternate rendering mode",null);
    public static final PackOptionBinding FSR2_SCALE=new PackOptionBinding("FSR2_SCALE",PackOptionBinding.Kind.NUMBER,"-1","IterationRP FSR2 render scale selector",null);
    public static final PackOptionBinding CUSTOM_RENDER_RESOLUTION=new PackOptionBinding("CUSTOM_RENDER_RESOLUTION",PackOptionBinding.Kind.BOOLEAN,"false","IterationRP custom internal resolution",null);
    public static final PackOptionBinding CUSTOM_RENDER_RESOLUTION_X=new PackOptionBinding("CUSTOM_RENDER_RESOLUTION_X",PackOptionBinding.Kind.NUMBER,"1920","IterationRP custom internal width",null);
    public static final PackOptionBinding CUSTOM_RENDER_RESOLUTION_Y=new PackOptionBinding("CUSTOM_RENDER_RESOLUTION_Y",PackOptionBinding.Kind.NUMBER,"1080","IterationRP custom internal height",null);
    public static final PackOptionBinding TAAU=new PackOptionBinding("TAAU",PackOptionBinding.Kind.BOOLEAN,"false","Photon temporal upscaling enabled",null);
    public static final PackOptionBinding TAAU_RENDER_SCALE=new PackOptionBinding("TAAU_RENDER_SCALE",PackOptionBinding.Kind.NUMBER,"0.75","Photon TAAU render scale",null);
    public static final PackOptionBinding REFRACTION=new PackOptionBinding("Refraction",PackOptionBinding.Kind.BOOLEAN,"true","Sildur water refraction warp",null);
    public static final PackOptionBinding RAIN_DROPS=new PackOptionBinding("Rain_Drops",PackOptionBinding.Kind.BOOLEAN,"true","Sildur rain drop warp",null);
    public static final PackOptionBinding DISTORTION_STRENGTH=new PackOptionBinding("DISTORTION_STRENGTH",PackOptionBinding.Kind.NUMBER,"0","Sundial lens distortion strength",null);
    public static final PackOptionBinding HAND_SWAYING=new PackOptionBinding("HAND_SWAYING",PackOptionBinding.Kind.NUMBER,"0","Complementary first-person hand sway strength",null);
    public static final PackOptionBinding WORLD_CURVATURE=new PackOptionBinding("WORLD_CURVATURE",PackOptionBinding.Kind.BOOLEAN,"false","BSL world curvature enabled",null);
    public static final PackOptionBinding WORLD_CURVATURE_SIZE=new PackOptionBinding("WORLD_CURVATURE_SIZE",PackOptionBinding.Kind.NUMBER,"256","BSL world curvature radius",null);
    public static final PackOptionBinding TAA_SELECTIVE=new PackOptionBinding("TAA_SELECTIVE",PackOptionBinding.Kind.BOOLEAN,"false","BSL selective TAA mode",null);
    public static final PackOptionBinding RETRO_FILTER=new PackOptionBinding("RETRO_FILTER",PackOptionBinding.Kind.BOOLEAN,"false","BSL retro filter mode",null);

    private static final List<PackOptionBinding> ALL=List.of(
        ALPHA_BLEND,EXPOSURE_VALUE,SUNRISE_ROTATION,VFOG_STAINED,TRANSLUCENT_COLORED_SHADOWS,
        DISTANT_HORIZONS_SHADOWMAP,SHADOW_MAP_BIAS,TAA,SCREENSHOT_MODE,TAA_UPSCALING,SCALE_FACTOR,
        TAA_MODE,TAA_JITTER,UNDERWATER_DISTORTION,WATER_REFRACTION_INTENSITY,SR_ENABLE,RENDERING_MODE,
        FSR2_SCALE,CUSTOM_RENDER_RESOLUTION,CUSTOM_RENDER_RESOLUTION_X,CUSTOM_RENDER_RESOLUTION_Y,
        TAAU,TAAU_RENDER_SCALE,REFRACTION,RAIN_DROPS,DISTORTION_STRENGTH,HAND_SWAYING,WORLD_CURVATURE,
        WORLD_CURVATURE_SIZE,TAA_SELECTIVE,RETRO_FILTER);
    private static final Map<String,PackOptionBinding> BY_KEY;

    static {
        var map=new LinkedHashMap<String,PackOptionBinding>();
        for (var binding:ALL) if (map.put(binding.key(),binding)!=null) throw new IllegalStateException("duplicate option binding "+binding.key());
        BY_KEY=Collections.unmodifiableMap(map);
    }

    public static List<PackOptionBinding> all() { return ALL; }
    public static PackOptionBinding find(String key) { return BY_KEY.get(key); }
    public static List<PackOptionBinding> forFamily(ShaderPackFamily family) {
        return ALL.stream().filter(binding -> binding.family()==null||binding.family()==family).toList();
    }
}
