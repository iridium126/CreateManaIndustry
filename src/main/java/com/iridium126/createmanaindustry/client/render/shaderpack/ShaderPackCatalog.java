package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.*;

/** Single per-family descriptor: structural identity predicates, option bindings and MODEL leaf metadata. */
public final class ShaderPackCatalog {
    private ShaderPackCatalog(){}

    private record Predicate(String path,String regex) {}
    public record LeafSpec(String id,int material,boolean terrainJitter) {}
    record FamilyEntry(ShaderPackFamily family,List<Predicate> predicates,
            List<PackOptionBinding> options,LeafSpec leaf) {}

    private static final class Builder {
        private final ShaderPackFamily family;
        private List<Predicate> predicates=List.of();
        private List<PackOptionBinding> options=List.of();
        private LeafSpec leaf;
        Builder(ShaderPackFamily family){this.family=family;}
        Builder predicates(Predicate... values){predicates=List.of(values);return this;}
        Builder options(PackOptionBinding... values){options=List.of(values);return this;}
        Builder leaf(String id,int materialId,boolean terrainJitter){leaf=new LeafSpec(id,materialId,terrainJitter);return this;}
        FamilyEntry build(){return new FamilyEntry(family,List.copyOf(predicates),
                List.copyOf(options),leaf);}
    }
    private static Builder family(ShaderPackFamily family){return new Builder(family);}
    private static Predicate predicate(String path,String regex){return new Predicate(path,regex);}
    private static PackOptionBinding number(ShaderPackFamily family,String key,String fallback,String meaning){
        return new PackOptionBinding(key,PackOptionBinding.Kind.NUMBER,fallback,meaning,family);
    }
    private static PackOptionBinding flag(ShaderPackFamily family,String key,String fallback,String meaning){
        return new PackOptionBinding(key,PackOptionBinding.Kind.BOOLEAN,fallback,meaning,family);
    }
    private static ShaderPackFamily none(){return null;}

    private static final List<PackOptionBinding> GLOBAL_OPTIONS=List.of(
            flag(none(),"TAA","true","Temporal anti-aliasing enabled"),
            flag(none(),"SCREENSHOT_MODE","false","Pack screenshot mode disables motion capture"),
            flag(none(),"TAA_UPSCALING","false","Bliss temporal upscaling enabled"),
            number(none(),"SCALE_FACTOR","0.75","Bliss TAA upscaling render scale"),
            number(none(),"TAA_MODE","0","BSL TAA mode selector"),
            number(none(),"TAA_JITTER","1","Complementary TAA jitter weight"),
            flag(none(),"UNDERWATER_DISTORTION","true","Underwater refraction warp enabled"),
            number(none(),"WATER_REFRACTION_INTENSITY","2","Complementary water refraction strength"),
            number(none(),"SR_ENABLE","0","External super-resolution bridge enabled"),
            flag(none(),"RENDERING_MODE","false","IterationRP alternate rendering mode"),
            number(none(),"FSR2_SCALE","-1","IterationRP FSR2 render scale selector"),
            flag(none(),"CUSTOM_RENDER_RESOLUTION","false","IterationRP custom internal resolution"),
            number(none(),"CUSTOM_RENDER_RESOLUTION_X","1920","IterationRP custom internal width"),
            number(none(),"CUSTOM_RENDER_RESOLUTION_Y","1080","IterationRP custom internal height"),
            flag(none(),"TAAU","false","Photon temporal upscaling enabled"),
            number(none(),"TAAU_RENDER_SCALE","0.75","Photon TAAU render scale"),
            flag(none(),"Refraction","true","Sildur water refraction warp"),
            flag(none(),"Rain_Drops","true","Sildur rain drop warp"),
            number(none(),"DISTORTION_STRENGTH","0","Sundial lens distortion strength"),
            number(none(),"HAND_SWAYING","0","Complementary first-person hand sway strength"),
            flag(none(),"WORLD_CURVATURE","false","BSL world curvature enabled"),
            number(none(),"WORLD_CURVATURE_SIZE","256","BSL world curvature radius"),
            flag(none(),"TAA_SELECTIVE","false","BSL selective TAA mode"),
            flag(none(),"RETRO_FILTER","false","BSL retro filter mode"));
    private static final Map<ShaderPackFamily,FamilyEntry> ENTRIES=buildEntries();
    private static final List<PackOptionBinding> OPTIONS;
    private static final Map<String,PackOptionBinding> OPTION_BY_KEY;

    static {
        var options=new ArrayList<PackOptionBinding>();
        for (var entry:ENTRIES.values()) options.addAll(entry.options());
        options.addAll(GLOBAL_OPTIONS);
        OPTIONS=List.copyOf(options);
        var byKey=new LinkedHashMap<String,PackOptionBinding>();
        for (var binding:OPTIONS) if (byKey.put(binding.key(),binding)!=null)
            throw new IllegalStateException("duplicate option binding "+binding.key());
        OPTION_BY_KEY=Collections.unmodifiableMap(byKey);
    }

    private static Map<ShaderPackFamily,FamilyEntry> buildEntries() {
        var entries=new EnumMap<ShaderPackFamily,FamilyEntry>(ShaderPackFamily.class);
        var builders=List.of(
            family(ShaderPackFamily.PHOTON)
                .predicates(predicate("program/d4_deferred_shading.fsh","read_clouds_and_aurora"),
                            predicate("program/d1_clouds.fsh","CLOUDS_SCALE"))
                .leaf("Photon",10005,false),
            family(ShaderPackFamily.COMPLEMENTARY)
                .predicates(predicate("program/deferred1.glsl","GetClouds"),
                            predicate("lib/atmospherics/clouds/mainClouds.glsl","GetClouds"))
                .leaf("Complementary",10009,true),
            family(ShaderPackFamily.BSL)
                .predicates(predicate("program/deferred1.glsl","DrawCloudVolumetric"),
                            predicate("lib/atmospherics/clouds.glsl","DrawCloudSkybox"))
                .options(number(ShaderPackFamily.BSL,"ALPHA_BLEND","0","BSL scene encoding: 0 = power 2.2, 1 = linear"))
                .leaf("BSL",10500,false),
            family(ShaderPackFamily.SOLAS)
                .predicates(predicate("programs/deferred1.glsl","computeVolumetricClouds"),
                            predicate("lib/atmosphere/volumetricClouds.glsl","sampleTotalLength"))
                .leaf("Solas",10314,true),
            family(ShaderPackFamily.SILDUR)
                .predicates(predicate("deferred.fsh","funClouds3D"),
                            predicate("deferred.fsh","funPanoramaSky"))
                .options(number(ShaderPackFamily.SILDUR,"Nearshadowplane","0.05","Sildur near shadow plane for log distortion"),
                         number(ShaderPackFamily.SILDUR,"Farshadowplane","0.8","Sildur far shadow plane for log distortion"),
                         number(ShaderPackFamily.SILDUR,"shadowDistance","110","Sildur shadow distance for log distortion"))
                .leaf("Sildur’s",10018,false),
            family(ShaderPackFamily.BLISS)
                .predicates(predicate("dimensions/composite1.fsh","skyFromTex"),
                            predicate("lib/volumetricClouds.glsl","renderLayer"))
                .options(flag(ShaderPackFamily.BLISS,"TRANSLUCENT_COLORED_SHADOWS","false","Bliss translucent colored shadow transmission"),
                         flag(ShaderPackFamily.BLISS,"DISTANT_HORIZONS_SHADOWMAP","false","Bliss option that disables xy shadow distortion"))
                .leaf("Bliss",56,false),
            family(ShaderPackFamily.ITERATION)
                .predicates(predicate("deferred3.fsh","NubisCumulus"),
                            predicate("Lib/IndividualFounctions/NUBIS.glsl","marchingPos"))
                .options(number(ShaderPackFamily.ITERATION,"SHADOW_MAP_BIAS","0.9","iterationT shadow distortion slider"))
                .leaf("iterationT",7030,false),
            family(ShaderPackFamily.ITERATION_RP)
                .predicates(predicate("composite20.fsh","Sky_Overworld_FS"),
                            predicate("Lib/Programs/Composite/Soild_FS.glsl",
                                "framebuffer_mainOutput\\s*=\\s*texelFetch\\(FBTEX_ALT_OUTPUT"),
                            predicate("Lib/Programs/Composite/Sky_Overworld_FS.glsl","NubisCumulus"))
                .options(number(ShaderPackFamily.ITERATION_RP,"SUNRISE_ROTATION","0","IterationRP shadow sunrise yaw in degrees"),
                         flag(ShaderPackFamily.ITERATION_RP,"VFOG_STAINED","false","IterationRP stained volumetric fog"))
                .leaf("IterationRP",4,false),
            family(ShaderPackFamily.SUNDIAL_LITE)
                .predicates(predicate("programs/composite/Composite4.frag","sampleClouds"),
                            predicate("libs/Cloud.glsl","realisticCloud"))
                .options(number(ShaderPackFamily.SUNDIAL_LITE,"EXPOSURE_VALUE","0","Sundial HDR exposure offset"))
                .leaf("Sundial Lite",16896,false),
            family(ShaderPackFamily.MAKEUP)
                .predicates(predicate("common/final_fragment.glsl","custom_sigmoid\\s*\\("),
                            predicate("common/composite_vertex.glsl","exposure\\s*=\\s*clamp\\s*\\(\\s*luma\\s*\\("))
                ,
            family(ShaderPackFamily.KAPPA)
                .predicates(predicate("program/grade/grading.fsh","tonemapOperator\\s*\\(\\s*sceneHDR\\s*\\)"),
                            predicate("program/deferred/accumulate.fsh","colorHistorySampler"))
                ,
            family(ShaderPackFamily.VANILLA_PLUS)
                .predicates(predicate("program/grade/grading.fsh","tonemapReinhard\\s*\\(\\s*sceneHDR\\s*\\)"),
                            predicate("program/deferred/skyboxApply.fsh","sceneColor"))
                ,
            family(ShaderPackFamily.DRDESTENS)
                .predicates(predicate("lib/composite/color.glsl","vec3\\s+getAlbedo\\s*\\(\\s*vec2\\s+coord\\s*\\)"),
                            predicate("composite13.fsh","tm_reinhard_sqrt\\s*\\(\\s*color\\s*\\*\\s*EXPOSURE"))
                ,
            family(ShaderPackFamily.SUPER_DUPER_VANILLA)
                .predicates(predicate("main/composite14.glsl","modifiedReinhardJodieExtended\\s*\\(\\s*postColOut"),
                            predicate("lib/lighting/shdDistort.glsl","getDistortShape\\s*\\("))
        );
        for (var builder:builders) {
            var entry=builder.build();
            if (entries.put(entry.family(),entry)!=null)
                throw new IllegalStateException("duplicate family entry "+entry.family());
        }
        for (var family:ShaderPackFamily.values()) if (!entries.containsKey(family))
            throw new IllegalStateException("missing family entry "+family);
        return Collections.unmodifiableMap(entries);
    }

    static FamilyEntry entry(ShaderPackFamily family){return ENTRIES.get(family);}
    static int matchedPredicates(ShaderPackFamily family,ShaderPackInventory inventory){
        int matched=0;
        var entry=ENTRIES.get(family);
        if(entry!=null)for(var predicate:entry.predicates())
            if(inventory.containsCode(predicate.path(),predicate.regex()))matched++;
        return matched;
    }
    static int predicateCount(ShaderPackFamily family){
        var entry=ENTRIES.get(family);
        return entry==null?0:entry.predicates().size();
    }
    public static LeafSpec leaf(ShaderPackFamily family){
        var entry=ENTRIES.get(family);
        return entry==null?null:entry.leaf();
    }
    public static PackOptionBinding option(String key){return OPTION_BY_KEY.get(key);}
    public static List<PackOptionBinding> optionBindings(){return OPTIONS;}
}
