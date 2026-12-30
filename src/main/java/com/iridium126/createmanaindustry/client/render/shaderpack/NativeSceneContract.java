package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.*;
import java.util.regex.Pattern;

/** Structural scene contracts migrated from the historical native compositor. No pack-name matching. */
public record NativeSceneContract(String id,int buffer,int compositeIndex,String readerPath,
        String readPattern,String operationPattern,float gamma,boolean alphaBlendEncoding,boolean hdr) {
    public boolean writesLinearRadiance() { return id.equals("iteration-rp-linear"); }
    public boolean acceptsActiveSource(String source) {
        String code=ShaderPackInventory.code(source);
        return matches(code,"uniform\\s+sampler2D\\s+colortex"+buffer+"\\s*;")&&matches(code,readPattern)&&matches(code,operationPattern);
    }
    public float gammaForAlphaBlend(double value){return alphaBlendEncoding?(value==0?2:1):gamma;}
    public float effectiveGamma(){return gammaForAlphaBlend(ActivePackOptions.doubleValue(PackOptionBindings.ALPHA_BLEND));}
    public String evidence(){return readerPath+" -> colortex"+buffer+"; "+(alphaBlendEncoding?"effective ALPHA_BLEND encoding":"gamma="+gamma);}

    private sealed interface Requirement permits SourceMatches, ContainsCode, Draws {}
    private record SourceMatches(String path,String regex) implements Requirement {}
    private record ContainsCode(String path,String regex) implements Requirement {}
    private record Draws(String path,int buffer) implements Requirement {}
    private record Spec(NativeSceneContract contract,String entry,String companion,List<Requirement> requirements) {
        Spec(NativeSceneContract contract,List<Requirement> requirements){this(contract,null,null,requirements);}
    }

    private static final String ITERATION_RP_READER="Lib/Programs/Composite/Volumetric_FS.glsl";
    private static final List<Spec> CONTRACTS=List.of(
        new Spec(new NativeSceneContract("iteration-rp-linear",6,51,ITERATION_RP_READER,
                "texelFetch\\s*\\(\\s*colortex6\\b","framebuffer_mainOutput\\s*=\\s*vec4\\s*\\(\\s*max\\(color",1,false,true),List.of(
                new Draws(ITERATION_RP_READER,6),
                new ContainsCode(ITERATION_RP_READER,"texelFetch\\s*\\(\\s*FBTEX_MAIN_OUTPUT\\b"),
                new ContainsCode("Lib/Settings.glsl","FBTEX_MAIN_OUTPUT\\s+colortex6\\b"),
                new SourceMatches("Lib/Programs/Composite/Soild_FS.glsl","colortex6Format\\s*=\\s*RGBA16F"))),
        new Spec(new NativeSceneContract("layered-linear",0,1,"program/c1_blend_layers.fsh",
                "fragment_color\\s*=\\s*texture\\s*\\(\\s*colortex0\\b","fragment_color\\s*=\\s*blend_layers_with_fog\\s*\\(",1,false,false),
                "world0/composite1.fsh","include/global.glsl",List.of()),
        new Spec(new NativeSceneContract("forward-power",0,1,"program/composite1.glsl",
                "vec3\\s+color\\s*=\\s*texelFetch\\s*\\(\\s*colortex0\\b","color\\s*=\\s*pow\\s*\\(\\s*color\\s*,\\s*vec3\\s*\\(\\s*2\\.2\\s*\\)",2.2f,false,false),
                "world0/composite1.fsh","program/composite.glsl",List.of()),
        new Spec(new NativeSceneContract("forward-alpha-blend",0,0,"program/composite.glsl",
                "vec4\\s+color\\s*=\\s*texture2D\\s*\\(\\s*colortex0\\b","gl_FragData\\s*\\[\\s*0\\s*]\\s*=\\s*color\\s*;",2,true,false),
                "world0/composite.fsh","lib/settings.glsl",List.of(
                new ContainsCode("program/gbuffers_terrain.glsl","albedo\\.rgb\\s*=\\s*sqrt\\s*\\(\\s*max\\s*\\(\\s*albedo\\.rgb"))),
        new Spec(new NativeSceneContract("forward-lighting-power",0,0,"programs/composite.glsl",
                "vec3\\s+color\\s*=\\s*texture2D\\s*\\(\\s*colortex0\\b","color\\s*=\\s*pow\\s*\\(\\s*color\\s*,\\s*vec3\\s*\\(\\s*2\\.2\\s*\\)",2.2f,false,false),
                "composite.fsh","programs/gbuffers_terrain.glsl",List.of(
                new ContainsCode("lib/lighting/gbuffersLighting.glsl","albedo\\.rgb\\s*=\\s*pow\\s*\\(\\s*max\\s*\\(\\s*finalColor"))),
        new Spec(new NativeSceneContract("deferred-four-power",4,1,"composite1.fsh",
                "vec4\\s+albedo\\s*=\\s*texture2D\\s*\\(\\s*colortex4\\b","albedo\\.rgb\\s*=\\s*pow\\s*\\(\\s*albedo\\.rgb\\s*,\\s*vec3\\s*\\(\\s*2\\.2\\s*\\)",2.2f,false,false),
                "deferred1.fsh","shaders.settings",List.of(
                new Draws("deferred1.fsh",4),new Draws("composite1.fsh",4))),
        new Spec(new NativeSceneContract("deferred-hdr-lut",3,14,"programs/composite/Composite14.frag",
                "textureLod\\s*\\(\\s*colortex3\\b","return\\s+color\\s*\\*\\s*pow\\s*\\(\\s*averageBrightness\\s*\\+\\s*1e-5\\s*,\\s*-\\s*(?:AVERAGE_EXPOSURE_STRENGTH|[0-9]+(?:\\.[0-9]+)?)\\s*\\)\\s*\\*\\s*0\\.2\\s*;",1,false,true),
                "composite14.fsh","programs/composite/Composite0.frag",List.of(
                new SourceMatches("programs/composite/Composite13.frag","const\\s+int\\s+colortex3Format\\s*=\\s*RGBA16F\\s*;"),
                new SourceMatches("shaders.properties","(?m)^\\s*texture\\.composite\\.colortex7\\s*=[^\\r\\n]*AtmosphereTransmittance\\.bin\\s+TEXTURE_2D\\s+RGB16\\b")))
    );

    public static List<NativeSceneContract> detect(ShaderPackInventory inventory) {
        var found=new ArrayList<NativeSceneContract>();
        for (var spec:CONTRACTS) {
            var contract=spec.contract();
            boolean requirements=true;
            for (var requirement:spec.requirements()) {
                if (!satisfies(inventory,requirement)) { requirements=false; break; }
            }
            if (!requirements) continue;
            if (spec.entry()!=null) {
                String reader=ShaderPackInventory.code(inventory.source(contract.readerPath()));
                if (inventory.source(spec.entry()).isEmpty()||inventory.source(spec.companion()).isEmpty()
                        ||!matches(reader,contract.readPattern())||!matches(reader,contract.operationPattern())) continue;
                var overrides=Pattern.compile("(?m)^\\s*texture\\.composite\\.colortex"+contract.buffer()+"\\s*=([^\\r\\n]*)").matcher(inventory.source("shaders.properties"));
                boolean overridden=false;
                while (overrides.find()) if (!overrides.group(1).contains("TEXTURE_3D")) { overridden=true; break; }
                if (overridden) continue;
            }
            found.add(contract);
        }
        return List.copyOf(found);
    }
    private static boolean satisfies(ShaderPackInventory inventory,Requirement requirement) {
        return switch (requirement) {
            case SourceMatches s -> matches(inventory.source(s.path()),s.regex());
            case ContainsCode c -> inventory.containsCode(c.path(),c.regex());
            case Draws d -> drawsTo(inventory.source(d.path()),d.buffer());
        };
    }
    private static boolean drawsTo(String source,int buffer){return matches(source,"/\\*\\s*DRAWBUFFERS\\s*:\\s*"+buffer+"\\s*\\*/")||matches(source,"/\\*\\s*RENDERTARGETS\\s*:\\s*"+buffer+"\\s*\\*/");}
    private static boolean matches(String source,String pattern){return Pattern.compile(pattern,Pattern.DOTALL).matcher(source).find();}
}
