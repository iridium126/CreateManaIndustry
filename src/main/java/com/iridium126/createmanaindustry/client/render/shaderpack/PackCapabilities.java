package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.List;

/** Evidence, not a pack-name/version allowlist. Unknown scene encodings use the display-space path. */
public record PackCapabilities(String family, WorldPath worldPath, int sceneBuffer,
        int mistBuffer, int glowBuffer, String evidence,NativeSceneContract nativeScene,
        WorldEffectContract effects, List<NativeSceneContract> nativeSceneVariants) {
    public PackCapabilities {
        nativeSceneVariants=nativeSceneVariants==null?List.of():List.copyOf(nativeSceneVariants);
    }
    public enum WorldPath { BASELINE, SCENE, TRANSLUCENT, HDR, RAW, LINEAR_BLEND }
    public static PackCapabilities detect(ShaderPackInventory inv,RawLayerPatchPlan raw) {
        String shadows=inv.source("lib/Shadows.glsl"), settings=inv.source("lib/Shadow_Params.glsl");
        String composite=inv.source("programs/composite/Composite14.frag");
        if(raw.rawLayers())return new PackCapabilities("curve-encoded",WorldPath.RAW,
                -1,raw.mistBuffer(),raw.glowBuffer(),"complete curve-layer patch; unused attachments checked",null,
                WorldEffectContract.IDENTITY,List.of());
        // These are contracts for the currently implemented conversion equations, not family-name guesses.
        String all=String.join("\n",inv.sources().values());
        String translucent=ShaderPackInventory.code(inv.source("dimensions/composite3.fsh"));
        if(!shadows.isEmpty()&&!settings.isEmpty()&&all.contains("TRANSLUCENT_COLORED_SHADOWS")
                &&ShaderPackInventory.code(all).matches("(?s).*texelFetch(?:2D)?\\s*\\(\\s*colortex4\\s*,\\s*ivec2\\s*\\(\\s*10\\s*,\\s*37\\s*\\).*"))
            if(translucent.matches("(?s).*color\\s*\\*=\\s*\\(\\s*1(?:\\.0)?\\s*-\\s*TranslucentShader\\.a\\s*\\).*color\\s*\\+=\\s*TranslucentShader\\.rgb\\s*\\*\\s*10(?:\\.0)?\\s*;.*"))
            return new PackCapabilities("log-shadow/translucent",WorldPath.TRANSLUCENT,2,-1,-1,
                    "shadow library + exposure texel contract",null,
                    new WorldEffectContract(
                            new WorldEffectContract.Exposure(1,4,10,37,0.1f,1f,0.125f,32f,"",0f),
                            WorldEffectContract.Radiance.UNITY),List.of());
        var resolution=NativeSceneContract.resolve(inv);
        if(resolution.selected()!=null){
            var scene=resolution.selected();
            var path=scene.writesLinearRadiance()?WorldPath.LINEAR_BLEND:scene.hdr()?WorldPath.HDR:WorldPath.SCENE;
            return new PackCapabilities(scene.id(),path,scene.buffer(),-1,-1,scene.evidence(),scene,scene.effects(),
                    resolution.variants());
        }
        return new PackCapabilities("unclassified",WorldPath.BASELINE,-1,-1,-1,
                resolution.reason().isBlank()?"native scene/exposure semantics unproven":resolution.reason(),null,
                WorldEffectContract.IDENTITY,List.of());
    }
}
