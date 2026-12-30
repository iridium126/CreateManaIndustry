package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import java.util.ArrayList;
import java.util.List;

/** One declarative identity table shared by native sky, cloud and frame-generation detection. */
public enum ShaderPackFamily {
    PHOTON("photon",XessFgPack.PHOTON,"program/gbuffers_all_solid.vsh","clip_pos.xy \\+= taa_offset",
            match("program/d4_deferred_shading.fsh","read_clouds_and_aurora"),
            match("program/d1_clouds.fsh","CLOUDS_SCALE")),
    COMPLEMENTARY("complementary",XessFgPack.COMPLEMENTARY,"program/final.glsl","WATER_REFRACTION_INTENSITY",
            match("program/deferred1.glsl","GetClouds"),
            match("lib/atmospherics/clouds/mainClouds.glsl","GetClouds")),
    BSL("bsl",XessFgPack.BSL,"program/composite5.glsl","void UnderwaterDistort",
            match("program/deferred1.glsl","DrawCloudVolumetric"),
            match("lib/atmospherics/clouds.glsl","DrawCloudSkybox")),
    SOLAS("solas",XessFgPack.SOLAS,"lib/antialiasing/jitter.glsl","offset \\*= 0.5",
            match("programs/deferred1.glsl","computeVolumetricClouds"),
            match("lib/atmosphere/volumetricClouds.glsl","sampleTotalLength")),
    SILDUR("sildur",XessFgPack.SILDUR,"final.fsh","fake_refract",
            match("deferred.fsh","funClouds3D"),
            match("deferred.fsh","funPanoramaSky")),
    BLISS("bliss",XessFgPack.BLISS,"lib/TAA_jitter.glsl","const vec2\\[8] offsets",
            match("dimensions/composite1.fsh","skyFromTex"),
            match("lib/volumetricClouds.glsl","renderLayer")),
    ITERATION("iteration",XessFgPack.ITERATION,"shaders.properties","uniform.vec2.taaJitter",
            match("deferred3.fsh","NubisCumulus"),
            match("Lib/IndividualFounctions/NUBIS.glsl","marchingPos")),
    ITERATION_RP("iteration-rp",XessFgPack.ITERATION_RP,"shaders.properties","taaJitterIndex \\* 0\\.754877666",
            match("composite20.fsh","Sky_Overworld_FS"),
            match("Lib/Programs/Composite/Soild_FS.glsl","framebuffer_mainOutput\\s*=\\s*texelFetch\\(FBTEX_ALT_OUTPUT"),
            match("Lib/Programs/Composite/Sky_Overworld_FS.glsl","NubisCumulus")),
    SUNDIAL_LITE("sundial-lite",XessFgPack.SUNDIAL,"programs/composite/Composite14.frag","DISTORTION_STRENGTH",
            match("programs/composite/Composite4.frag","sampleClouds"),
            match("libs/Cloud.glsl","realisticCloud"));

    private record Predicate(String path,String regex) {}

    private final String id;
    private final XessFgPack xessFg;
    private final String xessSource, xessContract;
    private final List<Predicate> predicates;

    ShaderPackFamily(String id, XessFgPack xessFg, String xessSource, String xessContract, Predicate... predicates) {
        this.id=id;this.xessFg=xessFg;this.xessSource=xessSource;this.xessContract=xessContract;
        this.predicates=List.of(predicates);
    }

    private static Predicate match(String path,String regex) {
        return new Predicate(path,regex);
    }

    public String id(){return id;}
    public XessFgPack xessFg(){return xessFg;}

    public boolean matches(ShaderPackInventory inventory) {
        for (var predicate:predicates) if(!inventory.containsCode(predicate.path,predicate.regex)) return false;
        return true;
    }

    public boolean matchesXess(ShaderPackInventory inventory) {
        return xessFg!=null&&inventory.containsCode(xessSource,xessContract);
    }

    public static List<ShaderPackFamily> detect(ShaderPackInventory inventory) {
        var matches=new ArrayList<ShaderPackFamily>();
        for (var family:values()) if(family.matches(inventory)) matches.add(family);
        return matches;
    }

    public static ShaderPackFamily byId(String id) {
        for (var family:values()) if(family.id.equals(id)) return family;
        return null;
    }
}
