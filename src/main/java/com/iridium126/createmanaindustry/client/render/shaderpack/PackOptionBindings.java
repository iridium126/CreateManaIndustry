package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compatibility facade over the single family catalog; definitions live in {@link ShaderPackCatalog}. */
public final class PackOptionBindings {
    private PackOptionBindings() {}

    public static final PackOptionBinding ALPHA_BLEND=ShaderPackCatalog.option("ALPHA_BLEND");
    public static final PackOptionBinding EXPOSURE_VALUE=ShaderPackCatalog.option("EXPOSURE_VALUE");
    public static final PackOptionBinding SUNRISE_ROTATION=ShaderPackCatalog.option("SUNRISE_ROTATION");
    public static final PackOptionBinding VFOG_STAINED=ShaderPackCatalog.option("VFOG_STAINED");
    public static final PackOptionBinding TRANSLUCENT_COLORED_SHADOWS=ShaderPackCatalog.option("TRANSLUCENT_COLORED_SHADOWS");
    public static final PackOptionBinding DISTANT_HORIZONS_SHADOWMAP=ShaderPackCatalog.option("DISTANT_HORIZONS_SHADOWMAP");
    public static final PackOptionBinding SHADOW_MAP_BIAS=ShaderPackCatalog.option("SHADOW_MAP_BIAS");
    public static final PackOptionBinding NEAR_SHADOW_PLANE=ShaderPackCatalog.option("Nearshadowplane");
    public static final PackOptionBinding FAR_SHADOW_PLANE=ShaderPackCatalog.option("Farshadowplane");
    public static final PackOptionBinding SHADOW_DISTANCE=ShaderPackCatalog.option("shadowDistance");

    public static final PackOptionBinding TAA=ShaderPackCatalog.option("TAA");
    public static final PackOptionBinding SCREENSHOT_MODE=ShaderPackCatalog.option("SCREENSHOT_MODE");
    public static final PackOptionBinding TAA_UPSCALING=ShaderPackCatalog.option("TAA_UPSCALING");
    public static final PackOptionBinding SCALE_FACTOR=ShaderPackCatalog.option("SCALE_FACTOR");
    public static final PackOptionBinding TAA_MODE=ShaderPackCatalog.option("TAA_MODE");
    public static final PackOptionBinding TAA_JITTER=ShaderPackCatalog.option("TAA_JITTER");
    public static final PackOptionBinding UNDERWATER_DISTORTION=ShaderPackCatalog.option("UNDERWATER_DISTORTION");
    public static final PackOptionBinding WATER_REFRACTION_INTENSITY=ShaderPackCatalog.option("WATER_REFRACTION_INTENSITY");
    public static final PackOptionBinding SR_ENABLE=ShaderPackCatalog.option("SR_ENABLE");
    public static final PackOptionBinding RENDERING_MODE=ShaderPackCatalog.option("RENDERING_MODE");
    public static final PackOptionBinding FSR2_SCALE=ShaderPackCatalog.option("FSR2_SCALE");
    public static final PackOptionBinding CUSTOM_RENDER_RESOLUTION=ShaderPackCatalog.option("CUSTOM_RENDER_RESOLUTION");
    public static final PackOptionBinding CUSTOM_RENDER_RESOLUTION_X=ShaderPackCatalog.option("CUSTOM_RENDER_RESOLUTION_X");
    public static final PackOptionBinding CUSTOM_RENDER_RESOLUTION_Y=ShaderPackCatalog.option("CUSTOM_RENDER_RESOLUTION_Y");
    public static final PackOptionBinding TAAU=ShaderPackCatalog.option("TAAU");
    public static final PackOptionBinding TAAU_RENDER_SCALE=ShaderPackCatalog.option("TAAU_RENDER_SCALE");
    public static final PackOptionBinding REFRACTION=ShaderPackCatalog.option("Refraction");
    public static final PackOptionBinding RAIN_DROPS=ShaderPackCatalog.option("Rain_Drops");
    public static final PackOptionBinding DISTORTION_STRENGTH=ShaderPackCatalog.option("DISTORTION_STRENGTH");
    public static final PackOptionBinding HAND_SWAYING=ShaderPackCatalog.option("HAND_SWAYING");
    public static final PackOptionBinding WORLD_CURVATURE=ShaderPackCatalog.option("WORLD_CURVATURE");
    public static final PackOptionBinding WORLD_CURVATURE_SIZE=ShaderPackCatalog.option("WORLD_CURVATURE_SIZE");
    public static final PackOptionBinding TAA_SELECTIVE=ShaderPackCatalog.option("TAA_SELECTIVE");
    public static final PackOptionBinding RETRO_FILTER=ShaderPackCatalog.option("RETRO_FILTER");

    private static final List<PackOptionBinding> ALL=ShaderPackCatalog.optionBindings();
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
    public static List<PackOptionBinding> forFamilies(List<ShaderPackFamily> families) {
        if (families.isEmpty()) return forFamily(null);
        return ALL.stream().filter(binding -> binding.family()==null||families.contains(binding.family())).toList();
    }
}
