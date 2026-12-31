package com.iridium126.createmanaindustry.client.xessfg;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import com.iridium126.createmanaindustry.client.render.shaderpack.SourceView;
import com.iridium126.createmanaindustry.client.render.shaderpack.StructureRule;

/** Declarative screen-space and super-resolution contract for one shader-pack family. */
public record XessFgContract(CoordinateRule coordinates,HandRule hand,ZeroJitter zeroJitter,
        DlssRule dlss,boolean terrainFlatNormalsRepair,boolean terrainGeometryForwarding) {
    public XessFgContract {
        if(coordinates==null||hand==null||zeroJitter==null||dlss==null)
            throw new IllegalArgumentException("missing XeSS-FG contract section");
    }

    public record CoordinateRule(float[] x,float[] y,int stepMask,float divisor,float scale,
            int flipXMask,int flipYMask,Alternate alternate,Weight weight,R2 r2,Fsr fsr,
            Scale scaleRule,Reject reject,WarpRule warp) {
        public CoordinateRule {
            x=x.clone();y=y.clone();
            if(x.length!=y.length||x.length==0)throw new IllegalArgumentException("invalid jitter table");
        }
    }
    public record Alternate(String option,float fallback,float value){}
    public record Weight(String option,float fallback,float[] values){
        public Weight { values=values.clone(); }
        public float resolve(XessFgPack.Options options){
            int index=(int)options.number(option,fallback);
            return index>=0&&index+1<values.length?values[index]:values[values.length-1];
        }
    }
    public record R2(float xCoeff,float yCoeff,boolean plusOne,int stepMod,float range,
            float defaultWeight,float alternateWeight,String weightFlag,boolean weightFlagFallback,
            boolean yAspect){
        public float weight(XessFgPack.Options options){
            return weightFlag!=null&&options.flag(weightFlag,weightFlagFallback)?alternateWeight:defaultWeight;
        }
    }
    public record Fsr(int[] periods,double[] scales,String option,float optionFallback,
            String customFlag,String customX,float customXDefault,String customY,float customYDefault){
        public Fsr { periods=periods.clone();scales=scales.clone(); }
    }
    public record Scale(String flag,boolean fallback,String option,float optionDefault,boolean forcesTaa){}
    public record Reject(String numberKey,float numberFallback,String flagKey,boolean flagFallback,
            String alsoFlagKey,boolean alsoFlagFallback){}
    public record WarpRule(XessFgCoordinates.Warp fluidWarp,XessFgCoordinates.Warp rainWarp,
            XessFgCoordinates.Warp optionWarp,String enableFlag,boolean enableDefault,
            String rainFlag,boolean rainDefault,Strength strength,String option,float optionFallback,
            float factor){
        public enum Strength { NONE, FIXED, FLUID_OPTION, FLUID_SCALE, OPTION }
    }

    public record HandRule(Kind kind,StructureRule structure,
            String option,float optionFallback,float[] values,float valueFallback,
            String flag,boolean flagFallback,String radiusOption,float radiusFallback){
        public enum Kind { NONE, SWAY, WORLD_CURVATURE }
        public HandRule { values=values==null?new float[0]:values.clone(); }
        public static HandRule none(){return new HandRule(Kind.NONE,null,null,0,new float[0],0,null,false,null,0);}
        public static HandRule sway(StructureRule structure,String option,float fallback,float[] values,float valueFallback){
            return new HandRule(Kind.SWAY,structure,option,fallback,values,valueFallback,null,false,null,0);
        }
        public static HandRule curvature(StructureRule structure,
                String flag,boolean flagFallback,String radiusOption,float radiusFallback){
            return new HandRule(Kind.WORLD_CURVATURE,structure,null,0,new float[0],0,
                    flag,flagFallback,radiusOption,radiusFallback);
        }
        public boolean present(ShaderPackInventory inventory){
            return kind!=Kind.NONE&&structure!=null&&structure.matches(SourceView.of(inventory));
        }
    }

    public record ZeroJitter(boolean always,String flag,boolean fallback){
        public static final ZeroJitter NONE=new ZeroJitter(false,null,false);
        public static final ZeroJitter ALWAYS=new ZeroJitter(true,null,false);
        public static ZeroJitter flag(String flag,boolean fallback){return new ZeroJitter(false,flag,fallback);}
        public boolean active(XessFgPack.Options options){
            return always||(flag!=null&&options.flag(flag,fallback));
        }
    }

    public record DlssRule(boolean rejectInternalUpscale,boolean finalWithoutTaa,String finalRejectFlag,
            boolean finalRejectFallback,boolean copySceneHistory,String scaleFlag,boolean scaleFlagFallback,
            String scaleOption,float scaleDefault,boolean scaleRequiresTaa,
            int[] fixedTexelBuffers,String fixedTexelKind){
        public static final DlssRule NONE=new DlssRule(false,false,null,false,false,null,false,null,1,false,
                new int[0],"");
        public DlssRule { fixedTexelBuffers=fixedTexelBuffers.clone(); }
        public static DlssRule of(boolean rejectInternalUpscale,boolean finalWithoutTaa,String finalRejectFlag,
                boolean finalRejectFallback,boolean copySceneHistory,String scaleFlag,boolean scaleFlagFallback,
                String scaleOption,float scaleDefault,boolean scaleRequiresTaa,
                int[] fixedTexelBuffers,String fixedTexelKind){
            return new DlssRule(rejectInternalUpscale,finalWithoutTaa,finalRejectFlag,finalRejectFallback,
                    copySceneHistory,scaleFlag,scaleFlagFallback,scaleOption,scaleDefault,scaleRequiresTaa,
                    fixedTexelBuffers,fixedTexelKind);
        }
        public float rasterScale(XessFgPack.Options options,boolean taa){
            if(scaleFlag==null||!options.flag(scaleFlag,scaleFlagFallback)||(scaleRequiresTaa&&!taa))return 1f;
            return options.number(scaleOption,scaleDefault);
        }
        public boolean hasFixedTexel(int buffer){
            for(int value:fixedTexelBuffers)if(value==buffer)return true;
            return false;
        }
    }
}
