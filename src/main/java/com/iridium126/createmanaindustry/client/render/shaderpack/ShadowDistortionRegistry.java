package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.List;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;

/** Loading-session backed shadow convention resolver; absence and ambiguity never imply identity distortion. */
public final class ShadowDistortionRegistry {
    private static final List<ShadowDistortionConvention> CONVENTIONS=List.of(new QuarticShadowDistortion(),new EuclideanShadowDistortion(),new LogShadowDistortion(),new SundialShadowDistortion(),new IterationTShadowDistortion());
    private static String signature="";
    private static PackShadowParams params=PackShadowParams.NONE;
    private static boolean recognized;
    private ShadowDistortionRegistry(){}
    public static ShadowDistortionConvention detect(List<String> texts) {
        ShadowDistortionConvention result=null;
        for (var convention:CONVENTIONS) {
            if (!convention.detects(texts)) continue;
            if (result!=null) return null;
            result=convention;
        }
        return result;
    }
    public static PackShadowParams resolveForCurrentPack(){
        var current=ShaderPackSession.current();
        String next=current.revision()+"/"+EuclideanShadowDistortion.shadowDistance();
        if(next.equals(signature))return params;
        signature=next;params=PackShadowParams.NONE;recognized=false;
        try {
            var convention=current.profile().shadowDistortion();
            params=convention==null?PackShadowParams.NONE:convention.resolve(current.profile().shadowTexts());
            recognized=params!=PackShadowParams.NONE;
        }catch(RuntimeException|LinkageError failure){CreateManaIndustry.LOGGER.warn(CMILog.SHADOW + "contract resolution failed",failure);params=PackShadowParams.NONE;}
        return params;
    }
    static PackShadowParams resolve(ShaderPackInventory inventory) {
        var texts=ShaderPackProfile.shadowSourceTexts(inventory);
        var convention=detect(texts);
        return convention==null?PackShadowParams.NONE:convention.resolve(texts);
    }

    public static boolean recognized(){resolveForCurrentPack();return recognized;}
}
