package com.iridium126.createmanaindustry.client.xessfg;

import com.iridium126.createmanaindustry.client.xessfg.XessFgContract.*;
import com.iridium126.createmanaindustry.client.render.shaderpack.StructureRule;
import com.iridium126.createmanaindustry.client.xessfg.XessFgCoordinates.Warp;

/** Source-derived data contracts for the recognized screen-space families. */
final class XessFgContracts {
    private XessFgContracts() {}

    private static final float[] COMMON_X={1,-1,5,3,-5,-7,3,7};
    private static final float[] COMMON_Y={-3,3,1,-5,5,-1,-7,7};
    private static final float[] ITERATION_X={-1,.50976f,.01951f,-.47073f,-.96098f,.54878f,.05853f,
            -.43171f,-.92196f,.58780f,.09755f,-.39269f,-.88294f,.62682f,.13657f,-.35367f};
    private static final float[] ITERATION_Y={-1,.13968f,-.72064f,.41904f,-.44128f,.69840f,-.16191f,
            .97776f,.11744f,-.74287f,.39680f,-.46351f,.67617f,-.18415f,.95553f,.09521f};
    private static final int[] ITERATION_RP_PERIODS={16,18,23,32,72};
    private static final double[] ITERATION_RP_SCALES={1,.6667,.5882,.5,.3333};

    static final XessFgContract BLISS=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,1,(1<<3)|(1<<6),(1<<6),null,null,null,null,
                    new Scale("TAA_UPSCALING",false,"SCALE_FACTOR",.75f,false),
                    new Reject(null,0,"SCREENSHOT_MODE",false,null,false),null),
            HandRule.none(),ZeroJitter.NONE,
            DlssRule.of(false,false,null,false,false,"TAA_UPSCALING",false,"SCALE_FACTOR",.75f,true,
                    new int[]{4},"BLISS_EXPOSURE"),true,false);

    static final XessFgContract BSL=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,1,0,0,
                    new Alternate("TAA_MODE",0,.5f),null,null,null,null,null,
                    new WarpRule(Warp.BSL_WATER,null,null,"UNDERWATER_DISTORTION",true,null,false,
                            WarpRule.Strength.FIXED,null,0,.0005f)),
            HandRule.curvature(StructureRule.all(
                    StructureRule.file("program/gbuffers_hand.glsl","position\\.y -= WorldCurvature\\(position\\.xz\\)"),
                    StructureRule.file("lib/vertex/worldCurvature.glsl","dot\\(pos, pos\\) / WORLD_CURVATURE_SIZE")),
                    "WORLD_CURVATURE",false,"WORLD_CURVATURE_SIZE",256),
            ZeroJitter.flag("TAA_SELECTIVE",false),
            DlssRule.of(false,true,"RETRO_FILTER",false,false,null,false,null,1,false,new int[0],""),
            false,false);

    static final XessFgContract COMPLEMENTARY=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,1,0,0,null,
                    new Weight("TAA_JITTER",1,new float[]{0,.125f,.33f,1f}),null,null,null,null,
                    new WarpRule(Warp.COMPLEMENTARY_WATER,null,null,"UNDERWATER_DISTORTION",true,null,false,
                            WarpRule.Strength.FLUID_OPTION,"WATER_REFRACTION_INTENSITY",2,.00035f)),
            HandRule.sway(StructureRule.file("lib/misc/handSway.glsl",
                    "gl_Position\\.x\\s*\\+=.*sin\\(frameTimeCounter \\* 0\\.86\\).*gl_Position\\.y\\s*\\+=.*cos\\(frameTimeCounter \\* 1\\.5\\)"),
                    "HAND_SWAYING",0,new float[]{0,.5f,1f,2f},0),
            ZeroJitter.ALWAYS,DlssRule.NONE,false,false);

    static final XessFgContract ITERATION=contract(
            new CoordinateRule(ITERATION_X,ITERATION_Y,15,1,.5f,0,0,null,null,null,null,null,null,null),
            HandRule.none(),ZeroJitter.NONE,
            DlssRule.of(false,false,null,false,false,null,false,null,1,false,new int[]{2},"TOP_LEFT"),
            false,false);

    static final XessFgContract ITERATION_RP=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,1,0,0,null,null,
                    new R2(.754877666f,.569840291f,true,16,1,1,1,null,false,false),
                    new Fsr(ITERATION_RP_PERIODS,ITERATION_RP_SCALES,"FSR2_SCALE",-1,
                            "CUSTOM_RENDER_RESOLUTION","CUSTOM_RENDER_RESOLUTION_X",1920,
                            "CUSTOM_RENDER_RESOLUTION_Y",1080),
                    null,new Reject("SR_ENABLE",0,null,false,"RENDERING_MODE",false),null),
            HandRule.none(),ZeroJitter.NONE,
            DlssRule.of(true,false,null,false,true,null,false,null,1,false,new int[0],""),
            false,true);

    static final XessFgContract PHOTON=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,1,0,0,null,null,
                    new R2(1.3247179572f,1.7548776662f,false,0,2,.33f,.5f,"TAAU",false,true),
                    null,new Scale("TAAU",false,"TAAU_RENDER_SCALE",.75f,true),null,null),
            HandRule.none(),ZeroJitter.NONE,
            DlssRule.of(false,false,null,false,false,"TAAU",false,"TAAU_RENDER_SCALE",.75f,false,
                    new int[]{5},"BOTTOM_LEFT"),false,false);

    static final XessFgContract SILDUR=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,1,1<<3,(1<<6)|(1<<7),null,null,null,null,null,null,
                    new WarpRule(Warp.SILDUR_REFRACTION,Warp.SILDUR_RAIN,null,"Refraction",true,
                            "Rain_Drops",true,WarpRule.Strength.FLUID_SCALE,null,0,.002f)),
            HandRule.none(),ZeroJitter.NONE,DlssRule.NONE,false,false);

    static final XessFgContract SOLAS=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,.5f,0,0,null,null,null,null,null,null,null),
            HandRule.none(),ZeroJitter.NONE,DlssRule.NONE,false,false);

    static final XessFgContract SUNDIAL=contract(
            new CoordinateRule(COMMON_X,COMMON_Y,7,16,1,0,0,null,null,
                    new R2(.7548776269f,.5698402524f,false,16,1,1,1,null,false,false),null,null,
                    new Reject(null,0,"SR_ENABLE",false,null,false),
                    new WarpRule(null,null,Warp.SUNDIAL_LENS,null,true,null,false,
                            WarpRule.Strength.OPTION,"DISTORTION_STRENGTH",0,1)),
            HandRule.none(),ZeroJitter.NONE,
            DlssRule.of(false,false,null,false,false,null,false,null,1,false,new int[]{6,7},"OPPOSITE_CORNERS"),
            false,false);

    private static XessFgContract contract(CoordinateRule coordinates,HandRule hand,ZeroJitter zeroJitter,
            DlssRule dlss,boolean flatNormalsRepair,boolean geometryForwarding){
        return new XessFgContract(coordinates,hand,zeroJitter,dlss,flatNormalsRepair,geometryForwarding);
    }
}
