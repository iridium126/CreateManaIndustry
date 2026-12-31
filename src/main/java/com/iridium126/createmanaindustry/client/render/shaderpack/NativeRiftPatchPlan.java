package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderRecipe.*;
import java.util.*;
import java.util.regex.*;

/** Whole-pack, full-path native sky candidates. Neither archive names nor version strings participate. */
public final class NativeRiftPatchPlan {
    public record Program(String array,int index,String marker,boolean required) {}
    private record ProgramSpec(boolean main,String path,String array,String marker,String producerAnchor) {
        static ProgramSpec main(String path,String array,String marker){return new ProgramSpec(true,path,array,marker,null);}
        static ProgramSpec producer(String path,String array,String anchor){return new ProgramSpec(false,path,array,"",anchor);}
    }
    private record Recipe(String id,List<ProgramSpec> programs,List<FileEdit> edits) {
        Recipe(List<ProgramSpec> programs,List<FileEdit> edits){this("default",programs,edits);}
    }
    private final String family,variant,reason;
    private final Map<String,String> originals,edits;
    private final List<Program> programs;
    private NativeRiftPatchPlan(String family,String variant,String reason,Map<String,String> originals,Map<String,String> edits,List<Program> programs) {
        this.family=family;this.variant=variant;this.reason=reason;this.originals=Map.copyOf(originals);this.edits=Map.copyOf(edits);this.programs=List.copyOf(programs);
    }
    public static NativeRiftPatchPlan disabled(String reason) { return new NativeRiftPatchPlan("unknown","",reason,Map.of(),Map.of(),List.of()); }
    public boolean enabled(){return !edits.isEmpty();}
    public String family(){return family;}
    public String variant(){return variant;}
    public String reason(){return reason;}
    public Map<String,String> edits(){return edits;}
    public List<Program> programs(){return programs;}
    public String transform(String path,String original) {
        path=ShaderPackInventory.normalize(path);
        if(!edits.containsKey(path))return original;
        if(!Objects.equals(originals.get(path),original))throw new IllegalStateException("Rift source changed during load: "+path);
        return edits.get(path);
    }
    public static NativeRiftPatchPlan prepare(ShaderPackInventory inventory) {
        var candidates=new ArrayList<NativeRiftPatchPlan>();
        var failures=new LinkedHashMap<ShaderPackFamily,String>();
        for (var family:ShaderPackFamily.values()) {
            var familyRecipes=new ArrayList<Recipe>();
            var base=RECIPES.get(family);
            if(base!=null)familyRecipes.add(base);
            familyRecipes.addAll(EXTRA_RECIPES.getOrDefault(family,List.of()));
            for (var recipe:familyRecipes) {
                try {
                    var builder=new Builder(inventory);
                    builder.apply(recipe);
                    candidates.add(new NativeRiftPatchPlan(family.id(),recipe.id(),
                            "default".equals(recipe.id())?"complete sky/celestial/cloud source preflight"
                                    :"complete sky/celestial/cloud source preflight ["+recipe.id()+"]",
                            inventory.sources(),builder.edits.edits(),builder.programs));
                } catch (RuntimeException error) {
                    failures.putIfAbsent(family,error.getMessage());
                }
            }
        }
        if (candidates.size()==1) return candidates.getFirst();
        if (candidates.size()>1) return disabled("ambiguous native sky recipes: "
                +candidates.stream().map(plan->plan.family()+(plan.variant().equals("default")?"":"["+plan.variant()+"]")).toList());
        var detected=ShaderPackFamily.detect(inventory);
        if (detected.size()==1) {
            var family=detected.getFirst();
            return new NativeRiftPatchPlan(family.id(),"","disabled: "+failureReason(failures,family),Map.of(),Map.of(),List.of());
        }
        if (!detected.isEmpty())
            return disabled("ambiguous native sky contracts: "+detected.stream().map(ShaderPackFamily::id).toList());
        return disabled("no native sky contract"+nearestFailure(inventory,failures));
    }

    private static String failureReason(Map<ShaderPackFamily,String> failures,ShaderPackFamily family) {
        String reason=failures.get(family);
        return reason!=null?reason:"no native sky recipe for "+family.id();
    }

    private static String nearestFailure(ShaderPackInventory inventory,Map<ShaderPackFamily,String> failures) {
        var near=ShaderPackFamily.nearMatches(inventory);
        if (near.isEmpty()) return "";
        var top=near.getFirst();
        return "; nearest "+top.family().id()+" "+top.matched()+"/"+top.total()+" ("+failureReason(failures,top.family())+")";
    }
    static final class Builder {
        final ShaderPackInventory inventory;final ShaderRecipe.Context edits;final List<Program> programs=new ArrayList<>();
        Builder(ShaderPackInventory inventory){this.inventory=inventory;edits=new ShaderRecipe.Context(inventory);}
        void apply(Recipe recipe) {
            for(var spec:recipe.programs()) register(spec);
            for(var edit:recipe.edits()) edits.apply(edit);
        }
        void register(ProgramSpec spec) {
            if(spec.main()) {
                register(spec.path(),spec.array(),spec.marker(),spec.marker().contains("Main"));
            } else {
                ShaderPackInventory.require(inventory.containsCode(spec.path(),spec.producerAnchor()),"missing native sky producer contract "+spec.path());
                register(spec.path(),spec.array(),"",false);
            }
        }
        void register(String path,String array,String marker,boolean required) {
            String prefix=array.toLowerCase(Locale.ROOT);
            List<String> entries=inventory.sources().keySet().stream().filter(p->p.matches("world0/"+prefix+"\\d*\\.fsh")).toList();
            if(entries.isEmpty())entries=inventory.sources().keySet().stream().filter(p->p.matches(prefix+"\\d*\\.fsh")).toList();
            int found=0;
            for(String entry:entries)if(includes(entry,path,new HashSet<>())) {
                String name=entry.substring(entry.lastIndexOf('/')+1,entry.length()-4).substring(prefix.length());
                programs.add(new Program(array,name.isEmpty()?0:Integer.parseInt(name),marker,required));found++;
            }
            ShaderPackInventory.require(found>0,"no actual "+array+" entry includes "+path);
        }
        boolean includes(String file,String target,Set<String> seen) {
            if(file.equals(target))return true;if(!seen.add(file))return false;
            Matcher matcher=Pattern.compile("(?m)^\\s*#include\\s+[\"<]([^\">]+)[\">]").matcher(ShaderPackInventory.code(inventory.source(file)));
            while(matcher.find()) {
                String include=matcher.group(1);
                String resolved=include.startsWith("/")?include.substring(1):java.nio.file.Path.of(file).getParent()==null?include:java.nio.file.Path.of(file).getParent().resolve(include).normalize().toString().replace('\\','/');
                if(includes(resolved,target,seen))return true;
            }
            return false;
        }
    }

    private static FileEdit file(String path,Step... steps){return new FileEdit(path,List.of(steps));}

    /** Additional version/fork variants per family; base recipes remain in RECIPES. */
    private static final Map<ShaderPackFamily,List<Recipe>> EXTRA_RECIPES=Map.of(
        ShaderPackFamily.COMPLEMENTARY,List.of(new Recipe("rethinking",
            List.of(ProgramSpec.main("program/deferred1.glsl","Deferred","cmiRiftMain_rethinking")),
            List.of(
                file("program/deferred1.glsl",
                    new MainPrelude("cmiRiftMain_rethinking"),
                    MainStart.first("bool cmiIsSky = false;\n"),
                    new After("skyFade\\s*=\\s*1\\.0\\s*;","cmiIsSky = true;\n"),
                    new Before("float\\s+cloudLinearDepth\\s*=\\s*1\\.0\\s*;","if (cmiIsSky) color.rgb = cmiNativeSky(color.rgb, normalize(playerPos), 2.2, 1.0);\ncmiMainView = true;\n"),
                    new After("color\\s*=\\s*mix\\s*\\(\\s*color\\s*,\\s*clouds\\.rgb\\s*,\\s*clouds\\.a\\s*\\)\\s*;","cmiMainView = false;\n")),
                file("lib/atmospherics/clouds/unboundClouds.glsl",
                    new Helper("GetVolumetricClouds"),
                    new After("float\\s+lTracePos\\s*=\\s*length\\s*\\(\\s*cloudPlayerPos\\s*\\)\\s*;","if (!cmiCloudVisible(cloudPlayerPos)) break;\n")),
                file("lib/atmospherics/clouds/reimaginedClouds.glsl",
                    new Helper("GetVolumetricClouds"),
                    new After("float\\s+lTracePos\\s*=\\s*length\\s*\\(\\s*cloudPlayerPos\\s*\\)\\s*;","if (!cmiCloudVisible(cloudPlayerPos)) break;\n"))
            )))
    );

    private static final Map<ShaderPackFamily,Recipe> RECIPES=Map.of(
        ShaderPackFamily.COMPLEMENTARY,new Recipe(
            List.of(ProgramSpec.main("program/deferred1.glsl","Deferred","cmiRiftMain_complementary")),
            List.of(
                file("program/deferred1.glsl",
                    new MainPrelude("cmiRiftMain_complementary"),
                    MainStart.first("bool cmiIsSky = false;\n"),
                    new After("skyFade\\s*=\\s*1\\.0\\s*;","cmiIsSky = true;\n"),
                    new Before("float\\s+cloudLinearDepth\\s*=\\s*1\\.0\\s*;","if (cmiIsSky) color.rgb = cmiNativeSky(color.rgb, normalize(playerPos), 2.2, 1.0);\ncmiMainView = true;\n"),
                    new After("color\\s*=\\s*mix\\s*\\(\\s*color\\s*,\\s*vec4\\s*\\(\\s*clouds\\.rgb\\s*,\\s*0\\.0\\s*\\)\\s*,\\s*clouds\\.a\\s*\\)\\s*;","cmiMainView = false;\n")),
                file("lib/atmospherics/clouds/unboundClouds.glsl",
                    new Helper("GetVolumetricClouds"),
                    new After("float\\s+lTracePos\\s*=\\s*length\\s*\\(\\s*cloudPlayerPos\\s*\\)\\s*;","if (!cmiCloudVisible(cloudPlayerPos)) break;\n")),
                file("lib/atmospherics/clouds/reimaginedClouds.glsl",
                    new Helper("GetVolumetricClouds"),
                    new After("float\\s+lTracePos\\s*=\\s*length\\s*\\(\\s*cloudPlayerPos\\s*\\)\\s*;","if (!cmiCloudVisible(cloudPlayerPos)) break;\n"))
            )),
        ShaderPackFamily.BSL,new Recipe(
            List.of(ProgramSpec.main("program/deferred1.glsl","Deferred","cmiRiftMain_bsl")),
            List.of(
                file("program/deferred1.glsl",
                    new MainPrelude("cmiRiftMain_bsl"),
                    new Before("vec4\\s+cloud\\s*=\\s*vec4\\s*\\(\\s*0\\.0\\s*\\)\\s*;","if (z >= 1.0 && isEyeInWater <= 1) color.rgb = cmiNativeSky(color.rgb, normalize(mat3(gbufferModelViewInverse) * viewPos.xyz), 1.0, 1.0);\ncmiMainView = true;\n"),
                    new Before("cloudViewLength\\s*/=\\s*cloudMaxDistance\\s*;","cmiMainView = false;\n")),
                file("lib/atmospherics/clouds.glsl",
                    new Helper("DrawCloudSkybox"),
                    new Helper("DrawCloudVolumetric"),
                    new After("vec3\\s+planeCoord\\s*=\\s*wpos\\s*\\*\\s*\\(\\s*planeY\\s*/\\s*wpos\\.y\\s*\\)\\s*;","if (!cmiCloudVisible(planeCoord * CLOUD_SCALE)) { currentStep += sampleStep; continue; }\n"),
                    new After("if\\s*\\(\\s*sampleTotalLength\\s*>\\s*viewLengthSoftMax\\s*&&\\s*cloudMask\\s*==\\s*0\\.0\\s*\\)\\s*break\\s*;","if (!cmiCloudVisible(samplePos - cameraPos)) break;\n"))
            )),
        ShaderPackFamily.SOLAS,new Recipe(
            List.of(ProgramSpec.main("programs/deferred1.glsl","Deferred","cmiRiftMain_solas")),
            List.of(
                file("programs/deferred1.glsl",
                    new MainPrelude("cmiRiftMain_solas"),
                    new Before("computeVolumetricClouds\\s*\\(\\s*vc\\s*,","cmiMainView = true;\n"),
                    new After("computeVolumetricClouds\\s*\\([^;]+;","cmiMainView = false;\n"),
                    new Before("drawPlanarClouds\\s*\\(\\s*pc\\s*,","cmiMainView = true;\n"),
                    new After("drawPlanarClouds\\s*\\(\\s*pc\\s*,[^;]+;","cmiMainView = false;\n"),
                    new Before("skyColor\\s*\\*=\\s*1\\.0\\s*-\\s*blindFactor\\s*;","if (cmiRayActive(worldPos.xyz)) {\n skyColor = cmiNativeSky(skyColor, worldPos.xyz, 2.2, 1.0);\n #ifdef PLANAR_CLOUDS\n skyColor = fmix(skyColor, pc.rgb, pc.a * pc.a);\n #endif\n}\n"),
                    new Replace("color\\s*\\+=\\s*aurora\\s*;","if (!cmiRayActive(worldPos.xyz)) color += aurora;")),
                file("lib/atmosphere/volumetricClouds.glsl",
                    new Helper("computeVolumetricClouds"),
                    new After("if\\s*\\(cloud\\s*>\\s*0\\.99[^;]+break\\s*;","if (!cmiCloudVisible(rayPos - cameraPosition)) break;\n")),
                file("?planarClouds.glsl",
                    new Helper("drawPlanarClouds"),
                    new Before("float\\s+coordLength\\s*=\\s*length\\s*\\(\\s*planeCoord\\.xz\\s*\\)\\s*;","if (!cmiCloudVisible(planeCoord * 1000.0)) return;\n"))
            )),
        ShaderPackFamily.SILDUR,new Recipe(
            List.of(ProgramSpec.main("deferred.fsh","Deferred","cmiRiftMain_sildur")),
            List.of(
                file("deferred.fsh",
                    new MainPrelude("cmiRiftMain_sildur"),
                    new Before("#if\\s+Clouds\\s*==\\s*2\\s*\\|\\|\\s*Clouds\\s*==\\s*4(?=\\s*skyC)","skyC = cmiNativeSky(skyC, cpos, 1.0, 1.0);\ncmiMainView = true;\n"),
                    new Before("albedo\\.rgb\\s*=\\s*skyC\\s*;","cmiMainView = false;\n"),
                    new Helper("utilScreenSpace"),
                    new After("vec3\\s+intersection\\s*=\\s*tpos\\s*\\*\\s*\\(\\s*heightA[^;]+;","if (!cmiCloudVisible(intersection)) continue;\n"),
                    new After("for\\s*\\(int\\s+i\\s*=\\s*0;\\s*i\\s*<\\s*cloudIT;\\s*i\\+\\+\\)\\s*\\{","if (!cmiCloudVisible(progress_view - cameraPosition)) break;\n"))
            )),
        ShaderPackFamily.ITERATION,new Recipe(
            List.of(ProgramSpec.main("deferred3.fsh","Deferred","cmiRiftMain_iteration")),
            List.of(
                file("deferred3.fsh",
                    new MainPrelude("cmiRiftMain_iteration"),
                    new After("finalComposite\\s*\\+=\\s*atmosphere\\s*;","finalComposite = cmiNativeSky(finalComposite, worldDir, 1.0, MAIN_OUTPUT_FACTOR);\ncmiMainView = true;\n"),
                    new Before("finalComposite\\s*\\+=\\s*celestial\\s*\\*\\s*transmittance\\s*\\*\\s*200\\.0\\s*;","if (cmiRayActive(worldDir)) celestial = vec3(0.0);\ncmiMainView = false;\n")),
                file("Lib/IndividualFounctions/NUBIS.glsl",
                    new Helper("NubisCumulus"),
                    new After("for\\s*\\(int\\s+i\\s*=\\s*0;\\s*i\\s*<\\s*int\\(marchingSteps\\);[^)]*\\)\\s*\\{","if (!cmiCloudVisible(marchingPos - cameraPosition)) break;\n")),
                file("Lib/IndividualFounctions/PlanarClouds.glsl",
                    new Helper("PlanarClouds"),
                    new After("float\\s+intersection\\s*=\\s*RaySphereIntersection[^;]+;","if (!cmiCloudVisible(worldDir * intersection)) return;\n"))
            )),
        ShaderPackFamily.ITERATION_RP,new Recipe(
            List.of(ProgramSpec.main("Lib/Programs/Composite/Sky_Overworld_FS.glsl","Composite","cmiRiftMain_iterationRp")),
            List.of(
                file("Lib/Programs/Composite/Sky_Overworld_FS.glsl",
                    new MainPrelude("cmiRiftMain_iterationRp"),
                    new After("color\\s*\\+=\\s*atmosphere\\s*;","if (CmiRiftEnabled > 0.5) color = cmiNativeSky(color, worldDir, 1.0, 1.0);\ncmiMainView = true;"),
                    new Before("color\\s*\\+=\\s*celestial\\s*\\*\\s*transmittance\\s*\\*\\s*200\\.0\\s*;","if (CmiRiftEnabled > 0.5 && cmiRayActive(worldDir)) celestial = vec3(0.0);\ncmiMainView = false;\n")),
                file("Lib/Programs/Composite/Sky_End_FS.glsl",
                    new MainPrelude("cmiRiftMain_iterationRp"),
                    new After("PlanetEnd2\\(color,\\s*vec3\\(0\\.0\\),\\s*worldDir\\);","if (CmiRiftEnabled > 0.5) color = cmiNativeSky(color, worldDir, 1.0, 1.0);")),
                file("Lib/IndividualFunctions/NUBIS.glsl",
                    new Helper("NubisCumulus"),
                    new Before("vec4\\s+cloudPos\\s*=\\s*SetCloudPos\\(marchingPos,","if (!cmiCloudVisible(marchingPos - cameraPosition)) break;\n")),
                file("Lib/IndividualFunctions/PlanarClouds.glsl",
                    new Helper("PlanarClouds"),
                    new After("float\\s+intersection\\s*=\\s*RaySphereIntersection[^;]+;","if (!cmiCloudVisible(worldDir * intersection)) return;"))
            )),
        ShaderPackFamily.BLISS,new Recipe(
            List.of(
                ProgramSpec.producer("dimensions/deferred.fsh","Deferred","calculateAtmosphere"),
                ProgramSpec.producer("dimensions/composite3.fsh","Composite","cloudAlpha"),
                ProgramSpec.main("dimensions/composite1.fsh","Composite","cmiRiftMain_bliss"),
                ProgramSpec.main("dimensions/deferred2.fsh","Deferred","cmiRiftClouds_bliss_deferred"),
                ProgramSpec.main("dimensions/composite2.fsh","Composite","cmiRiftClouds_bliss_composite")),
            List.of(
                file("dimensions/composite1.fsh",
                    new MainPrelude("cmiRiftMain_bliss"),
                    new Before("#if\\s+defined\\s+OVERWORLD_SHADER\\s*&&\\s*defined\\s+VOLUMETRIC_CLOUDS\\s*&&\\s*!defined\\s+CLOUDS_INTERSECT_TERRAIN(?=\\s*vec4\\s+Clouds)","Background = cmiNativeSky(Background, feetPlayerPos_normalized, 1.0, 1.0);\n"),
                    new Before("#if\\s+RESOURCEPACK_SKY\\s*==\\s*1\\s*\\|\\|\\s*RESOURCEPACK_SKY\\s*==\\s*2\\s*\\|\\|\\s*RESOURCEPACK_SKY\\s*==\\s*3(?=\\s*vec3\\s+resourcePackskyBox)","\n"),
                    new Before("gl_FragData\\[0\\]\\.rgb\\s*=\\s*clamp\\(fp10Dither\\(Background[^;]+;","Background = cmiNativeSky(Background, feetPlayerPos_normalized, 1.0, 1.0);\n#if defined OVERWORLD_SHADER && defined VOLUMETRIC_CLOUDS && !defined CLOUDS_INTERSECT_TERRAIN\nif (cmiRayActive(feetPlayerPos_normalized)) { vec4 cmiClouds = texture2D_bicubic_offset(colortex0, texcoord*CLOUDS_QUALITY, noise, RENDER_SCALE.x); Background = cmiNativeSky(vec3(0.0), feetPlayerPos_normalized, 1.0, 1.0) * cmiClouds.a + cmiClouds.rgb; }\n#endif\n"),
                    MainStart.unique("cmiMainView = true;\n")),
                file("dimensions/deferred2.fsh",
                    new MainPrelude("cmiRiftClouds_bliss_deferred"),
                    MainStart.unique("cmiMainView = true;\n")),
                file("dimensions/composite2.fsh",
                    new MainPrelude("cmiRiftClouds_bliss_composite"),
                    MainStart.unique("cmiMainView = true;\n")),
                file("lib/volumetricClouds.glsl",
                    new Helper("renderLayer"),
                    new Before("if\\s*\\(layer\\s*==\\s*2\\)\\s*\\{","if (!cmiCloudVisible(rayProgress - cameraPosition)) return vec4(COLOR, TOTAL_EXTINCTION);\n"),
                    new After("for\\s*\\(int\\s+i\\s*=\\s*0;\\s*i\\s*<\\s*QUALITY;\\s*i\\+\\+\\)\\s*\\{","if (!cmiCloudVisible(rayProgress - cameraPosition)) break;\n"))
            )),
        ShaderPackFamily.SUNDIAL_LITE,new Recipe(
            List.of(ProgramSpec.main("programs/composite/Composite4.frag","Composite","cmiRiftMain_sundial")),
            List.of(
                file("programs/composite/Composite4.frag",
                    new MainPrelude("cmiRiftMain_sundial"),
                    MainStart.unique("cmiMainView = true;\n"),
                    new After("solidColor\\.rgb\\s*=\\s*singleAtmosphereScattering[^;]+;","solidColor.rgb = cmiNativeSky(solidColor.rgb, worldDir, 1.0, 1.0);\nif (cmiRayActive(worldDir)) backColor = solidColor.rgb;\n")),
                file("libs/Cloud.glsl",
                    new Helper("sampleClouds"),
                    new After("vec4\\s+sampleClouds\\s*\\([^)]*\\)\\s*\\{","if (cmiMainView && CmiRiftEnabled > 0.5 && CmiSkyDimension == 0) {\n float cmiLimit = cmiRiftDistance(normalize(worldDir), CmiRift);\n if (cmiLimit > 0.0) backDepth = backDepth > 0.00001 ? min(backDepth, cmiLimit) : cmiLimit;\n}\n"),
                    new Helper("planeClouds"),
                    new After("float\\s+intersection\\s*=[^;]*planeCloudHeight[^;]*;","if (!cmiCloudVisible(worldDir * intersection)) return vec4(0.0);\n"))
            )),
        ShaderPackFamily.PHOTON,new Recipe(
            List.of(
                ProgramSpec.producer("program/d0_sky_map.fsh","Deferred","draw_sky"),
                ProgramSpec.main("program/d4_deferred_shading.fsh","Deferred","cmiRiftMain_photon"),
                ProgramSpec.main("program/d1_clouds.fsh","Deferred","cmiRiftClouds_photon"),
                ProgramSpec.main("program/d2_clouds_upscaling.fsh","Deferred","cmiRiftHistory_photon")),
            List.of(
                file("program/d4_deferred_shading.fsh",
                    new MainPrelude("cmiRiftMain_photon"),
                    MainStart.unique("cmiMainView = true;\n"),
                    new Before("#if\\s+defined\\s+WORLD_OVERWORLD\\s*&&\\s*defined\\s+BLOCKY_CLOUDS(?=\\s*fragment_color)","if (cmiRayActive(direction_world)) {\n fragment_color = cmiNativeSky(fragment_color, direction_world, 1.0, 1.0);\n #if defined WORLD_OVERWORLD\n fragment_color = fragment_color * clouds_and_aurora.w + clouds_and_aurora.xyz;\n #endif\n}\n"),
                    new After("vec3\\s+world_end_pos\\s*=\\s*position_world\\s*;","if (cmiRayActive(direction_world)) world_end_pos = world_start_pos + direction_world * cmiCloudLimit(direction_world, length(world_end_pos-world_start_pos));\n"),
                    new ReplaceAllRegex("(raymarch_blocky_clouds\\s*\\(\\s*world_start_pos\\s*,\\s*world_end_pos\\s*,\\s*)depth\\s*==\\s*1\\.0","$1(depth == 1.0 && !cmiRayActive(direction_world))",2)),
                file("program/d1_clouds.fsh",
                    new MainPrelude("cmiRiftClouds_photon"),
                    new After("float\\s+distance_to_terrain\\s*=[^;]+;","if (CmiRiftEnabled > 0.5 && CmiSkyDimension == 0) {\n float cmiLimit = cmiRiftDistance(normalize(ray_dir), CmiRift);\n if (cmiLimit > 0.0) distance_to_terrain = distance_to_terrain < 0.0 ? cmiLimit * CLOUDS_SCALE : min(distance_to_terrain, cmiLimit * CLOUDS_SCALE);\n}\n"),
                    new Before("clouds\\.xyz\\s*\\+=\\s*draw_aurora","if (!cmiRayActive(ray_dir))\n")),
                file("program/d2_clouds_upscaling.fsh",
                    new MainPrelude("cmiRiftHistory_photon"))
            )),
        ShaderPackFamily.DRDESTENS,new Recipe(
            List.of(ProgramSpec.main("deferred1.fsh","Deferred","cmiRiftMain_drdestens")),
            List.of(
                file("deferred1.fsh",
                    new MainPrelude("cmiRiftMain_drdestens"),
                    new After("vec4\\s+stars\\s*=\\s*getStars\\s*\\(\\s*playerDir\\s*\\)\\s*;",
                        "if (cmiRayActive(playerDir)) stars.a = 0.0;")),
                file("lib/sky.glsl",
                    new Prefix("{{riftSources}}\n"),
                    new Replace("return\\s+pow\\s*\\(\\s*color\\s*,\\s*vec3\\s*\\(\\s*GAMMA\\s*\\)\\s*\\)\\s*;",
                        "return cmiNativeSky(pow(color, vec3(GAMMA)), playerDir, 1.0, 1.0);"))
            ))
    );
}
