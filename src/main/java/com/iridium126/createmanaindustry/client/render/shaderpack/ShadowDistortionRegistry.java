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
    public static PackShadowParams resolveForCurrentPack(){
        String next=ShaderPackSession.current().revision()+"/"+EuclideanShadowDistortion.shadowDistance();
        if(next.equals(signature))return params;
        signature=next;params=PackShadowParams.NONE;recognized=false;
        try {
            params=resolve(ShaderPackSession.current().inventory());
            recognized=params!=PackShadowParams.NONE;
        }catch(RuntimeException|LinkageError failure){CreateManaIndustry.LOGGER.warn(CMILog.SHADOW + "contract resolution failed",failure);params=PackShadowParams.NONE;}
        return params;
    }
    static PackShadowParams resolve(ShaderPackInventory inventory) {
        // Inventory holds individual, unexpanded files. Complementary defines
        // shadowMapBias in lib/common.glsl and uses it in program/shadow.glsl.
        var candidates=inventory.sources().entrySet().stream().filter(e -> {
            String path=e.getKey().toLowerCase(java.util.Locale.ROOT);
            return path.endsWith(".properties") || path.contains("shadow") || path.contains("setting")
                    || path.equals("lib/common.glsl");
        }).map(java.util.Map.Entry::getValue).toList();
        PackShadowParams result=PackShadowParams.NONE;
        for (var convention:CONVENTIONS) {
            var match=convention.tryResolve(() -> candidates);
            if (match==null) continue;
            if (result!=PackShadowParams.NONE) return PackShadowParams.NONE;
            result=match;
        }
        return result;
    }

    public static boolean recognized(){resolveForCurrentPack();return recognized;}
}
