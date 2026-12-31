package com.iridium126.createmanaindustry.client.particles.shaderpack;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import java.util.regex.Pattern;

/** Structural receiver identities resolved by {@link ReceiverRules}; unrelated source changes stay accepted, ambiguous packs stay unknown. */
public record ShadowReceiverContract(String pack,boolean forward,String reason) {
    public static final String UNKNOWN="unknown";
    public static ShadowReceiverContract resolve(ShaderPackInventory inventory){
        return ReceiverRules.resolve(inventory);
    }
    public ModelShaderOptimization.Stages adapt(ModelShaderOptimization.Stages stages){
        if(!forward)throw new IllegalStateException(reason);
        var rules=ReceiverRules.forwardContract(pack);
        if(rules==null)
            throw new IllegalArgumentException("forward receiver rules missing for "+pack);
        String s=stages.fragment(),code=ShaderPackInventory.code(s);
        // This is the *effective* preprocessed CMI fragment, never the pack's shared program.
        if(!rules.lightingFunction().isEmpty()
                &&!Pattern.compile("\\bvoid\\s+"+Pattern.quote(rules.lightingFunction())+"\\s*\\(").matcher(code).find())
            throw new IllegalArgumentException("effective "+pack+" "+rules.lightingFunction()+" missing");
        for(var rule:rules.rules())
            s=visibility(s,rule.name(),rule.type(),rule.value(),rule.required(),rule.onlyWhenShadowSampled());
        return new ModelShaderOptimization.Stages(stages.vertex(),stages.geometry(),stages.tessControl(),stages.tessEval(),s);
    }
    private static String visibility(String source,String name,String type,String value,boolean required,
            boolean onlyWhenShadowSampled){
        String code=ShaderPackInventory.code(source);
        var m=Pattern.compile("\\b"+type+"\\s+"+name+"\\s*\\([^;{}]*\\)\\s*\\{").matcher(code);
        if(!m.find()){
            if(required||Pattern.compile("\\b"+name+"\\s*\\(").matcher(code).find())throw new IllegalArgumentException("effective "+name+" contract missing");
            return source;
        }
        int open=m.end()-1,end=open+1,depth=1;
        for(;end<code.length()&&depth>0;end++){char c=code.charAt(end);if(c=='{')depth++;else if(c=='}')depth--;}
        if(depth!=0||m.find())throw new IllegalArgumentException("ambiguous "+name+" definition");
        String body=code.substring(open,end);
        // SHADOW disabled / Nether variants contain baked skylight, not a scene shadow lookup.
        if(onlyWhenShadowSampled&&!Pattern.compile("Sample\\w*Shadow|shadowtex[01]").matcher(body).find())return source;
        if(Pattern.compile("\\b(?:imageStore|imageAtomic\\w*|atomic\\w*|discard|barrier)\\b").matcher(body).find())throw new IllegalArgumentException(name+" has observable effects");
        return source.substring(0,open)+"{ return "+value+"; }"+source.substring(end);
    }
}
