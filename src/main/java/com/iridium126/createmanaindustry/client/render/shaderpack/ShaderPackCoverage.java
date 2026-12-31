package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.ArrayList;
import java.util.List;

/** Explicit per-capability preflight result; unavailable entries keep their failing anchor or reason. */
public record ShaderPackCoverage(List<Entry> entries) {
    public record Entry(String capability,boolean covered,String target,String detail) {}

    public ShaderPackCoverage {
        entries=List.copyOf(entries);
    }

    public static ShaderPackCoverage from(ShaderPackProfile p){
        var entries=new ArrayList<Entry>();
        var caps=p.capabilities();
        boolean nativeWorld=caps.worldPath()!=PackCapabilities.WorldPath.BASELINE;
        entries.add(new Entry("world-path",nativeWorld,caps.worldPath().name(),
                caps.family()+": "+caps.evidence()));
        var raw=p.rawLayers();
        entries.add(new Entry("raw-layers",raw.enabled(),
                raw.rawLayers()?"colortex"+raw.mistBuffer()+","+raw.glowBuffer():"-",raw.reason()));
        var rift=p.rift();
        entries.add(new Entry("native-rift",rift.enabled(),
                rift.enabled()?rift.family()+(rift.variant().equals("default")?"":"["+rift.variant()+"]"):"-",rift.reason()));
        var clouds=p.clouds();
        entries.add(new Entry("cloud-density",clouds.enabled(),
                clouds.enabled()?clouds.family()+(clouds.variant().equals("default")?"":"["+clouds.variant()+"]"):"-",clouds.reason()));
        entries.add(new Entry("xess-fg",p.xessFg()!=null,
                p.xessFg()==null?"-":p.xessFg().name(),
                p.xessFg()==null?"no unambiguous XeSS source contract":"source coordinates and warp contract matched"));
        entries.add(new Entry("dlss",p.dlss()!=null,
                p.dlss()==null?"-":p.dlss().pass()+" / colortex"+p.dlss().color()+" / "+p.dlss().encoding(),
                p.dlssReason()));
        var distortion=p.shadowDistortion();
        entries.add(new Entry("shadow-distortion",distortion!=null,
                distortion==null?"-":distortion.glslMode()+" / "+distortion.displayName(),
                distortion==null?"unresolved or ambiguous shadow distortion convention":"source-shape convention resolved"));
        var receiver=p.receiver();
        entries.add(new Entry("shadow-receiver-forward",receiver.forward(),receiver.pack(),receiver.reason()));
        entries.add(new Entry("material-interface",p.materialInterfaceSupported(),receiver.pack(),
                p.materialInterfaceSupported()?"source-structure material interface contract":"not available for this receiver"));
        entries.add(new Entry("options",!p.optionBindings().isEmpty(),
                p.optionBindings().size()+" bindings",
                "detected="+p.families().stream().map(ShaderPackFamily::id).toList()
                        +" keys="+p.optionBindings().stream().map(PackOptionBinding::key).toList()));
        if(p.families().isEmpty()){
            var near=ShaderPackFamily.nearMatches(p.inventory());
            if(!near.isEmpty()){
                var top=near.getFirst();
                String hint="; nearest "+top.family().id()+" "+top.matched()+"/"+top.total();
                for(int index=0;index<entries.size();index++){
                    var entry=entries.get(index);
                    if(!entry.covered()&&!entry.detail().contains("nearest "))
                        entries.set(index,new Entry(entry.capability(),false,entry.target(),entry.detail()+hint));
                }
            }
        }
        return new ShaderPackCoverage(entries);
    }

    public List<String> lines(){
        var lines=new ArrayList<String>();
        for(var entry:entries)
            lines.add((entry.covered()?"[x] ":"[ ] ")+entry.capability()+" = "+entry.target()+" | "+entry.detail());
        return List.copyOf(lines);
    }

    public String summary(){
        var out=new StringBuilder();
        for(var entry:entries){
            if(!out.isEmpty())out.append("; ");
            out.append(entry.capability()).append('=').append(entry.covered()?entry.target():"-");
        }
        return out.toString();
    }
}
