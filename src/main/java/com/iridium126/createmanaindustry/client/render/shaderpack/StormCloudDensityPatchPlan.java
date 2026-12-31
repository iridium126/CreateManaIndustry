package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderRecipe.*;
import java.util.*;

/** Independently atomic density candidates. Stock coordinates, occupancy and history stay intact. */
public final class StormCloudDensityPatchPlan {
    private record Variant(String id,List<FileEdit> edits){}
    private final String family,variant,reason;
    private final Map<String,String> originals,edits;
    private StormCloudDensityPatchPlan(String family,String variant,String reason,Map<String,String> originals,Map<String,String> edits){
        this.family=family;this.variant=variant;this.reason=reason;this.originals=Map.copyOf(originals);this.edits=Map.copyOf(edits);
    }
    public static StormCloudDensityPatchPlan disabled(String reason){return new StormCloudDensityPatchPlan("unknown","",reason,Map.of(),Map.of());}
    public boolean enabled(){return !edits.isEmpty();}
    public String reason(){return reason;}
    public String family(){return family;}
    public String variant(){return variant;}
    public Map<String,String> edits(){return edits;}
    public String transform(String path,String source){
        path=ShaderPackInventory.normalize(path);if(!edits.containsKey(path))return source;
        ShaderPackInventory.require(Objects.equals(originals.get(path),source),"density source changed during load: "+path);
        return edits.get(path);
    }
    public static StormCloudDensityPatchPlan prepare(ShaderPackInventory inventory) {
        var candidates=new ArrayList<StormCloudDensityPatchPlan>();
        var failures=new LinkedHashMap<ShaderPackFamily,String>();
        for (var family:ShaderPackFamily.values()) {
            var familyVariants=new ArrayList<Variant>();
            var base=RECIPES.get(family);
            if(base!=null)familyVariants.add(new Variant("default",base));
            familyVariants.addAll(EXTRA_RECIPES.getOrDefault(family,List.of()));
            for (var variant:familyVariants) {
                try {
                    var context=new ShaderRecipe.Context(inventory);
                    for (var edit:variant.edits()) context.apply(edit);
                    candidates.add(new StormCloudDensityPatchPlan(family.id(),variant.id(),
                            "default".equals(variant.id())
                                    ?"preflight: world-position density; below rift; stock noise/occupancy/history"
                                    :"preflight: world-position density ["+variant.id()+"]; below rift; stock noise/occupancy/history",
                            inventory.sources(),context.edits()));
                } catch (RuntimeException error) {
                    failures.putIfAbsent(family,error.getMessage());
                }
            }
        }
        if (candidates.size()==1) return candidates.getFirst();
        if (candidates.size()>1) return disabled("ambiguous native density recipes: "
                +candidates.stream().map(plan->plan.family()+(plan.variant().equals("default")?"":"["+plan.variant()+"]")).toList());
        var detected=ShaderPackFamily.detect(inventory);
        if (detected.size()==1) {
            var family=detected.getFirst();
            return new StormCloudDensityPatchPlan(family.id(),"","disabled: "+failureReason(failures,family),Map.of(),Map.of());
        }
        if (!detected.isEmpty())
            return disabled("ambiguous native density contracts: "+detected.stream().map(ShaderPackFamily::id).toList());
        return disabled("no unambiguous native density contract"+nearestFailure(inventory,failures));
    }

    private static String failureReason(Map<ShaderPackFamily,String> failures,ShaderPackFamily family) {
        String reason=failures.get(family);
        return reason!=null?reason:"no native density recipe for "+family.id();
    }

    private static String nearestFailure(ShaderPackInventory inventory,Map<ShaderPackFamily,String> failures) {
        var near=ShaderPackFamily.nearMatches(inventory);
        if (near.isEmpty()) return "";
        var top=near.getFirst();
        return "; nearest "+top.family().id()+" "+top.matched()+"/"+top.total()+" ("+failureReason(failures,top.family())+")";
    }

    private static FileEdit file(String path,Step... steps){return new FileEdit(path,List.of(steps));}
    private static final String PLANAR_PREFIX="Lib/IndividualFounctions/PlanarClouds.glsl";
    private static final String PLANAR_PREFIX_RP="Lib/IndividualFunctions/PlanarClouds.glsl";

    /** Additional version/fork density variants per family. */
    private static final Map<ShaderPackFamily,List<Variant>> EXTRA_RECIPES=Map.of(
        ShaderPackFamily.COMPLEMENTARY,List.of(new Variant("rethinking",List.of(
            file("lib/atmospherics/clouds/mainClouds.glsl",
                new Prefix("{{riftSources}}\nvec3 cmiCloudCamera=vec3(0.0);\n"),
                new After("vec4\\s+clouds\\s*=\\s*vec4\\s*\\(\\s*0\\.0\\s*\\)\\s*;","cmiCloudCamera=cameraPos;")),
            file("lib/atmospherics/clouds/unboundClouds.glsl",
                new Wrap("GetCloudNoise","float m=cmiStormCloudDensity(tracePos-cmiCloudCamera); if(m==0.0)return 0.0; return cmiStock_GetCloudNoise(tracePos,cloudAltitude,lTracePosXZ,cloudPlayerPosY)*m;")),
            file("lib/atmospherics/clouds/reimaginedClouds.glsl",
                new After("if\\s*\\(GetCloudNoise\\(tracePos,\\s*tracePosM,\\s*cloudAltitude\\)\\)\\s*\\{","float cmiDensity=cmiStormCloudDensity(tracePos-cmiCloudCamera); if(cmiDensity==0.0)continue;"),
                new After("volumetricClouds\\.a\\s*=\\s*pow\\([^;]+;","volumetricClouds.a=cmiCloudOpacity(volumetricClouds.a,cmiDensity);"))
        )))
    );

    private static final Map<ShaderPackFamily,List<FileEdit>> RECIPES=Map.of(
        ShaderPackFamily.COMPLEMENTARY,List.of(
            file("lib/atmospherics/clouds/mainClouds.glsl",
                new Prefix("{{riftSources}}\nvec3 cmiCloudCamera=vec3(0.0);\n"),
                new After("cameraPos\\s*\\+=\\s*cameraPosOffset\\s*;","cmiCloudCamera=cameraPos;")),
            file("lib/atmospherics/clouds/unboundClouds.glsl",
                new Wrap("GetCloudNoise","float m=cmiStormCloudDensity(tracePos-cmiCloudCamera); if(m==0.0)return 0.0; return cmiStock_GetCloudNoise(tracePos,cloudAltitude,lTracePosXZ,cloudPlayerPosY)*m;")),
            file("lib/atmospherics/clouds/reimaginedClouds.glsl",
                new After("if\\s*\\(GetCloudNoise\\(tracePos,\\s*tracePosM,\\s*cloudAltitude\\)\\)\\s*\\{","float cmiDensity=cmiStormCloudDensity(tracePos-cmiCloudCamera); if(cmiDensity==0.0)continue;"),
                new ReplaceAll("Get2DCloudSample(cLightPos.xz) * cloudShadingM",
                        "cmiCloudOpacity(Get2DCloudSample(cLightPos.xz),cmiStormCloudDensity(tracePos-cmiCloudCamera+vec3((cLightPos.x-tracePosM.x)/cloudNarrowness,cLightPos.y-tracePosM.y,(cLightPos.z-tracePosM.z)/cloudNarrowness))) * cloudShadingM",2),
                new After("volumetricClouds\\.a\\s*=\\s*sqrt[^;]+;","volumetricClouds.a=cmiCloudOpacity(volumetricClouds.a,cmiDensity);"))
        ),
        ShaderPackFamily.BSL,List.of(
            file("lib/atmospherics/clouds.glsl",
                new Helper("CloudApplyDensity"),
                new Parameter("CloudApplyDensity","cmiDensityFactor"),
                new Parameter("CloudCombineDefault","cmiDensityFactor"),
                new Parameter("CloudCombineBlocky","cmiDensityFactor"),
                new After("noise\\s*\\*=\\s*CLOUD_DENSITY\\s*\\*\\s*0\\.125\\s*;","noise*=cmiDensityFactor;"),
                new Replace("float\\s+CloudSample\\s*\\(([^)]*)\\)","float CloudSample(vec2 coord,vec2 wind,float cloudGradient,float sunCoverage,float dither,float cmiDensityFactor)"),
                new After("float\\s+CloudSample\\s*\\([^)]*\\)\\s*\\{","if(cmiDensityFactor==0.0)return 0.0;"),
                new Replace("CloudSample\\(cloudCoord,\\s*wind,\\s*currentStep,\\s*sunCoverage,\\s*dither\\)","CloudSample(cloudCoord,wind,currentStep,sunCoverage,dither,cmiStormCloudDensity(planeCoord*CLOUD_SCALE))"),
                new Replace("CloudSample\\(cloudCoord,\\s*wind,\\s*cloudGradient,\\s*sunCoverage,\\s*dither\\)","CloudSample(cloudCoord,wind,cloudGradient,sunCoverage,dither,cmiStormCloudDensity(samplePos-cameraPos))"))
        ),
        ShaderPackFamily.BLISS,List.of(
            file("lib/volumetricClouds.glsl",
                new Wrap("GetAltostratusDensity","float m=cmiStormCloudDensity(pos-cameraPosition); if(m==0.0)return 0.0; return cmiStock_GetAltostratusDensity(pos)*m;"),
                new Wrap("GetCumulusDensity","float m=cmiStormCloudDensity(pos-cameraPosition); if(m==0.0)return 0.0; return cmiStock_GetCumulusDensity(layer,pos,LoD,minHeight,maxHeight)*m;"))
        ),
        ShaderPackFamily.SOLAS,List.of(
            file("lib/atmosphere/volumetricClouds.glsl",
                new Helper("CloudApplyDensity"),
                new Parameter("CloudApplyDensity","cmiDensityFactor"),
                new Parameter("CloudCombineDefault","cmiDensityFactor"),
                new After("noise\\s*\\*=\\s*density\\s*\\*\\s*0\\.125\\s*;","noise*=cmiDensityFactor;"),
                new Replace("float\\s+CloudSample\\s*\\([^)]*\\)","float CloudSample(vec2 coord,vec2 wind,float sampleAltitude,float thickness,float amount,float density,float cmiDensityFactor)"),
                new After("float\\s+CloudSample\\s*\\([^)]*\\)\\s*\\{","if(cmiDensityFactor==0.0)return 0.0;"),
                new Replace("float\\s+CloudSampleLowDetail\\s*\\([^)]*\\)","float CloudSampleLowDetail(vec2 coord,vec2 wind,float sampleAltitude,float thickness,float amount,float density,float cmiDensityFactor)"),
                new After("float\\s+CloudSampleLowDetail\\s*\\([^)]*\\)\\s*\\{","if(cmiDensityFactor==0.0)return 0.0;"),
                new Replace("CloudSample\\(cloudCoord,\\s*wind,\\s*sampleAltitude,\\s*thickness,\\s*amount,\\s*density\\)","CloudSample(cloudCoord,wind,sampleAltitude,thickness,amount,density,cmiStormCloudDensity(rayPos-cameraPosition))"),
                new Replace("CloudSampleLowDetail\\(cloudCoord\\s*\\+\\s*worldLightVec\\.xy,\\s*wind,\\s*sampleAltitudeL,\\s*thickness,\\s*amount,\\s*density\\)","CloudSampleLowDetail(cloudCoord+worldLightVec.xy,wind,sampleAltitudeL,thickness,amount,density,cmiStormCloudDensity(vec3(rayPos.x+worldLightVec.x*scale,rayPos.y+worldLightVec.y,rayPos.z+worldLightVec.y*scale)-cameraPosition))")),
            file("?planarClouds.glsl",
                new After("vec3\\s+planeCoord\\s*=[^;]+;","vec3 cmiPoint=planeCoord*1000.0;"),
                new Replace("float\\s+samplePlanarCloudNoise\\s*\\(vec2\\s+coord\\)","float samplePlanarCloudNoise(vec2 coord,float cmiDensityFactor)"),
                new After("float\\s+samplePlanarCloudNoise\\s*\\([^)]*\\)\\s*\\{","if(cmiDensityFactor==0.0)return 0.0;"),
                new Replace("return\\s+clamp\\(pow\\(noise,\\s*1\\.5\\),\\s*0\\.0,\\s*1\\.0\\);","return clamp(pow(noise,1.5)*cmiDensityFactor,0.0,1.0);"),
                new Replace("samplePlanarCloudNoise\\(coord\\)","samplePlanarCloudNoise(coord,cmiStormCloudDensity(cmiPoint))"),
                new Replace("samplePlanarCloudNoise\\(coord\\s*\\+\\s*worldLightVec\\.xz\\s*\\*\\s*0\\.025\\)","samplePlanarCloudNoise(coord+worldLightVec.xz*0.025,cmiStormCloudDensity(cmiPoint+vec3(worldLightVec.x,0.0,worldLightVec.z)*(20.0/(2.0-distanceFactor))))"))
        ),
        ShaderPackFamily.ITERATION,List.of(
            file("Lib/IndividualFounctions/NUBIS.glsl",
                new Before("vec2\\s+SampleDensity\\s*\\(","{{riftSources}}\n"),
                new After("float\\s+lightingDensity\\s*=\\s*0\\.0\\s*;","float cmiLightDensity=1.0;"),
                new After("vec4\\s+checkPos\\s*=\\s*SetCloudPos\\([^;]+;","cmiLightDensity=cmiStormCloudDensity(marchingPos+worldShadowVector*stepLength*noise-cameraPosition);"),
                new Replace("SampleDensity\\(checkPos,\\s*windDirection,\\s*i\\s*<\\s*3\\)\\.y","(cmiLightDensity==0.0?0.0:SampleDensity(checkPos,windDirection,i<3).y*cmiLightDensity)"),
                new Replace("vec2\\s+cloudDensity\\s*=\\s*SampleDensity\\(cloudPos,\\s*windDirection,\\s*true\\)\\s*;","float cmiDensity=cmiStormCloudDensity(marchingPos-cameraPosition); vec2 cloudDensity=cmiDensity==0.0?vec2(0.0):SampleDensity(cloudPos,windDirection,true)*cmiDensity;")),
            file(PLANAR_PREFIX,
                new Wrap("GetPlanarCloudsDensity","vec3 relative=vec3(position.x-cameraPosition.x,PC_ALTITUDE-cameraPosition.y,position.y-cameraPosition.z); float m=cmiStormCloudDensity(relative); if(m==0.0)return 0.0; return cmiStock_GetPlanarCloudsDensity(position,windDirection)*m;"),
                new Wrap("GetPlanarCloudsLightingDensity","vec3 relative=vec3(position.x-cameraPosition.x,PC_ALTITUDE-cameraPosition.y,position.y-cameraPosition.z); float m=cmiStormCloudDensity(relative); if(m==0.0)return 0.0; return cmiStock_GetPlanarCloudsLightingDensity(position,windDirection)*m;"))
        ),
        ShaderPackFamily.ITERATION_RP,List.of(
            file("Lib/IndividualFunctions/NUBIS.glsl",
                new Before("vec2\\s+SampleDensity\\s*\\(","{{riftSources}}\n"),
                new Replace("SampleDensity\\(checkPos,\\s*windDirection,\\s*i\\s*<\\s*3\\)\\.y","cmiStormCloudDensity(marchingPos + worldShadowVector * stepLength * noise - cameraPosition) * SampleDensity(checkPos, windDirection, i < 3).y"),
                new Replace("vec2\\s+cloudDensity\\s*=\\s*SampleDensity\\(cloudPos,\\s*windDirection,\\s*true\\)\\s*;","float cmiDensity = cmiStormCloudDensity(marchingPos - cameraPosition);\nvec2 cloudDensity = cmiDensity == 0.0 ? vec2(0.0) : SampleDensity(cloudPos, windDirection, true) * cmiDensity;"),
                new Replace("float\\s+cloudDensity\\s*=\\s*SampleDensity\\(checkPos,\\s*windDirection,\\s*false\\)\\.y;","vec3 cmiShadowPoint = checkPos.xyz - cameraPosition;\nfloat cloudDensity = SampleDensity(checkPos, windDirection, false).y * cmiStormCloudDensity(cmiShadowPoint);"),
                new Replace("cloudDensity\\s*=\\s*max\\(cloudDensity,\\s*SampleDensity\\(checkPos,\\s*windDirection,\\s*false\\)\\.y\\);","cmiShadowPoint = checkPos.xyz - cameraPosition;\ncloudDensity = max(cloudDensity, SampleDensity(checkPos, windDirection, false).y * cmiStormCloudDensity(cmiShadowPoint));")),
            file(PLANAR_PREFIX_RP,
                new Wrap("GetPlanarCloudsDensity","vec3 relative = vec3(position.x - cameraPosition.x, PC_ALTITUDE - cameraPosition.y, position.y - cameraPosition.z); float m = cmiStormCloudDensity(relative); if (m == 0.0) return 0.0; return cmiStock_GetPlanarCloudsDensity(position, coverageDensity, windDirection) * m;"),
                new Wrap("GetPlanarCloudsLightingDensity","vec3 relative = vec3(position.x - cameraPosition.x, PC_ALTITUDE - cameraPosition.y, position.y - cameraPosition.z); float m = cmiStormCloudDensity(relative); if (m == 0.0) return 0.0; return cmiStock_GetPlanarCloudsLightingDensity(position, coverageDensity, windDirection) * m;")),
            file("Lib/Programs/Composite/SkyImage_CS.glsl",
                new After("float\\s+cloudTransmittance\\s*=\\s*1\\.0\\s*;","cmiMainView = true; cmiCloudEnvironmentView = true;"))
        ),
        ShaderPackFamily.PHOTON,List.of(
            file("program/d1_clouds.fsh",
                MainStart.unique("cmiMainView=true;\n")),
            file("include/sky/clouds/cumulus.glsl",
                new Wrap("clouds_cumulus_density","vec3 relative=vec3(pos.x/CLOUDS_SCALE,(pos.y-planet_radius)/CLOUDS_SCALE+SEA_LEVEL-eyeAltitude,pos.z/CLOUDS_SCALE); float m=cmiStormCloudDensity(relative); if(m==0.0)return 0.0; return cmiStock_clouds_cumulus_density(pos)*m;")),
            file("include/sky/clouds/altocumulus.glsl",
                new Wrap("clouds_altocumulus_density","vec3 relative=vec3(pos.x/CLOUDS_SCALE,(pos.y-planet_radius)/CLOUDS_SCALE+SEA_LEVEL-eyeAltitude,pos.z/CLOUDS_SCALE); float m=cmiStormCloudDensity(relative); if(m==0.0)return 0.0; return cmiStock_clouds_altocumulus_density(pos)*m;")),
            file("include/sky/clouds/cumulus_congestus.glsl",
                new Wrap("clouds_cumulus_congestus_density","vec3 relative=vec3(pos.x/CLOUDS_SCALE,(pos.y-planet_radius)/CLOUDS_SCALE+SEA_LEVEL-eyeAltitude,pos.z/CLOUDS_SCALE); float m=cmiStormCloudDensity(relative); if(m==0.0)return 0.0; return cmiStock_clouds_cumulus_congestus_density(pos)*m;")),
            file("include/sky/clouds/cirrus.glsl",
                new Helper("clouds_cirrus_density"),
                new AppendAfterFunction("float\\s+clouds_cirrus_density\\s*\\(vec2\\s+coord,\\s*float\\s+altitude_fraction\\)\\s*\\{","float cmiCirrusViewDensity(vec2 coord,float altitude_fraction,vec3 cmiSample){\nvec3 relative=vec3(cmiSample.x/CLOUDS_SCALE,(cmiSample.y-planet_radius)/CLOUDS_SCALE+SEA_LEVEL-eyeAltitude,cmiSample.z/CLOUDS_SCALE); float m=cmiStormCloudDensity(relative); if(m==0.0)return 0.0; return clouds_cirrus_density(coord,altitude_fraction)*m;\n}\n"),
                new Replace("clouds_cirrus_density\\(sphere_pos\\.xz,\\s*altitude_fraction\\)","cmiCirrusViewDensity(sphere_pos.xz,altitude_fraction,dithered_pos)"),
                new Replace("clouds_cirrus_density\\(sphere_pos\\.xz,\\s*0\\.5\\)","cmiCirrusViewDensity(sphere_pos.xz,0.5,sphere_pos)")),
            file("include/sky/blocky_clouds.glsl",
                new Wrap("blocky_clouds_density","float m=cmiStormCloudDensity(world_pos-cameraPosition); if(m==0.0)return 0.0; return cmiStock_blocky_clouds_density(world_pos,altitude_fraction,layer_offset)*m;"))
        ),
        ShaderPackFamily.SUNDIAL_LITE,List.of(
            file("libs/Cloud.glsl",
                new Helper("blockyCloudDensity"),
                new After("float\\s+sampleCloudDensity\\s*=\\s*blockyCloudDensity\\(sampleCloudTexel\\)\\s*;","float cmiDensity=cmiStormCloudDensity(worldPos+worldDir*(intersection+(totalRayLength+0.5*rayLength)/cloudNoiseScale));"),
                new Replace("sampleCloudDensity\\s*>\\s*0\\.5\\s*&&\\s*cloudOpticalDepth\\s*==\\s*0\\.0","sampleCloudDensity > 0.5 && cmiDensity > 0.0 && cloudOpticalDepth == 0.0"),
                new Replace("cloudOpticalDepth\\s*\\+=\\s*rayLength\\s*\\*\\s*step\\(0\\.5,\\s*sampleCloudDensity\\)\\s*;","cloudOpticalDepth += rayLength*step(0.5,sampleCloudDensity)*cmiDensity;"),
                new After("float\\s+shadowOpticalDepth\\s*=\\s*0\\.0\\s*;","vec3 cmiShadowPoint=worldPos+worldDir*(intersection+hitLength);"),
                new Replace("shadowOpticalDepth\\s*\\+=\\s*rayLength\\s*\\*\\s*step\\(0\\.5,\\s*sampleCloudDensity\\)\\s*;","shadowOpticalDepth += rayLength*step(0.5,sampleCloudDensity)*cmiStormCloudDensity(cmiShadowPoint+shadowDir*(0.5*rayLength/cloudNoiseScale)); cmiShadowPoint+=shadowDir*(rayLength/cloudNoiseScale);"),
                new Wrap("realisticCloudDensity","vec3 relative=cloudPos-vec3(cameraPosition.x+CLOUD_REALISTIC_OFFSET_X,earthRadius+max(300.0,cameraPosition.y+WORLD_BASIC_HEIGHT),cameraPosition.z+CLOUD_REALISTIC_OFFSET_Z); float m=cmiStormCloudDensity(relative); if(m==0.0)return 0.0; return cmiStock_realisticCloudDensity(cloudPos,wind,cloudDistance,octaves,weights)*m;"),
                new After("cloudDensity\\s*=\\s*clamp\\(cloudDensity\\s*\\+\\s*PLANE_CLOUD_AMOUNT[^;]+;","cloudDensity*=cmiStormCloudDensity(worldPos+worldDir*intersection-vec3(0.0,earthRadius+max(300.0,cameraPosition.y+WORLD_BASIC_HEIGHT),0.0));"))
        ),
        ShaderPackFamily.SILDUR,List.of(
            file("deferred.fsh",
                new After("float\\s+cl\\s*=\\s*max[^;]+;","cl=cmiCloudOpacity(cl,cmiStormCloudDensity(intersection));"),
                new After("float\\s+cloud\\s*=\\s*\\(1\\.0\\s*-\\s*pow\\(0\\.4[^;]+;","cloud*=cmiStormCloudDensity(progress_view-cameraPosition);"))
        ),
        ShaderPackFamily.MAKEUP,List.of(
            file("common/deferred_fragment.glsl",
                new Prefix("{{riftSources}}\n"),
                new Before("blockColor\\.rgb\\s*=\\s*get_cloud\\s*\\(","cmiMainView = true;\n"),
                new After("blockColor\\.rgb\\s*=\\s*get_cloud\\s*\\([^;]+;","cmiMainView = false;\n")),
            file("lib/volumetric_clouds.glsl",
                new Prefix("{{riftSources}}\n"),
                new Before("if\\s*\\(\\s*current_opacity\\s*>\\s*0\\.0\\s*\\)\\s*\\{",
                    "current_opacity *= cmiStormCloudDensity(intersection_pos - base_pos);\n"))
        )
    );
}
