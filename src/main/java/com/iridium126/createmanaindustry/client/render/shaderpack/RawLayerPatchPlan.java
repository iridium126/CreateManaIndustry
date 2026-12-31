package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.*;

/** Whole-source candidate for the curve-encoded RAW mist/probe layers. Failed preflight exposes no source edits. */
public final class RawLayerPatchPlan {
    private final String reason;
    private final Map<String,String> originals,edits;
    private final int mistBuffer,glowBuffer;
    private RawLayerPatchPlan(String reason,Map<String,String> originals,Map<String,String> edits,int mistBuffer,int glowBuffer) {
        this.reason=reason;this.originals=Map.copyOf(originals);this.edits=Map.copyOf(edits);
        this.mistBuffer=mistBuffer;this.glowBuffer=glowBuffer;
    }
    public static RawLayerPatchPlan disabled(String reason) { return new RawLayerPatchPlan(reason,Map.of(),Map.of(),-1,-1); }
    public String reason(){return reason;}
    public Map<String,String> edits(){return edits;}
    public boolean enabled(){return !edits.isEmpty();}
    public boolean rawLayers(){return mistBuffer>=0;}
    public int mistBuffer(){return mistBuffer;}
    public int glowBuffer(){return glowBuffer;}
    public String transform(String path,String original) {
        String p=ShaderPackInventory.normalize(path);
        if(!edits.containsKey(p))return original;
        if(!Objects.equals(originals.get(p),original))throw new IllegalStateException("Shader source changed during candidate load: "+p);
        return edits.get(p);
    }
    public static RawLayerPatchPlan prepare(ShaderPackInventory inv) {
        if(inv.source("Lib/Settings.glsl").isEmpty()||inv.source("Lib/GbufferData.glsl").isEmpty())
            return disabled("no curve-encoded raw layer contract");
        try {
            var occupied=inv.colorBuffers();int a=-1,b=-1;
            try{a=free(occupied,9,32,1);var more=new HashSet<>(occupied);more.add(a);b=free(more,9,32,1);}catch(IllegalArgumentException unavailable){a=b=-1;}
            if(a<0||b<0)return disabled("no free raw layer attachment");
            String changed=new CurveEncodedSourcePatch(a,b).transformShader("composite.fsh",inv.source("composite.fsh"));
            if(changed==null)return disabled("composite.fsh raw layer anchors unavailable");
            return new RawLayerPatchPlan("complete curve-layer patch",inv.sources(),Map.of("composite.fsh",changed),a,b);
        } catch(RuntimeException failure) { return disabled("disabled: "+failure.getMessage()); }
    }
    private static int free(Set<Integer> used,int start,int end,int step){for(int id=start;id<end;id+=step)if(!used.contains(id))return id;throw new IllegalArgumentException("no proven free attachment slot");}
}
