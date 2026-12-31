package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRules;
import java.util.ArrayList;
import java.util.List;

/** Family identity enum; all predicates and capability metadata live in {@link ShaderPackCatalog}. */
public enum ShaderPackFamily {
    PHOTON("photon"),
    COMPLEMENTARY("complementary"),
    BSL("bsl"),
    SOLAS("solas"),
    SILDUR("sildur"),
    BLISS("bliss"),
    ITERATION("iteration"),
    ITERATION_RP("iteration-rp"),
    SUNDIAL_LITE("sundial-lite"),
    MAKEUP("makeup"),
    KAPPA("kappa"),
    VANILLA_PLUS("vanilla-plus"),
    DRDESTENS("drdestens"),
    SUPER_DUPER_VANILLA("super-duper-vanilla");

    public record NearMatch(ShaderPackFamily family,int matched,int total) {}

    private final String id;

    ShaderPackFamily(String id){this.id=id;}

    public String id(){return id;}
    public XessFgPack xessFg(){return XessFgRules.identity(this);}

    public boolean matches(ShaderPackInventory inventory) {
        return matchedPredicates(inventory)==predicateCount();
    }

    public int matchedPredicates(ShaderPackInventory inventory) {
        return ShaderPackCatalog.matchedPredicates(this,inventory);
    }

    public int predicateCount(){return ShaderPackCatalog.predicateCount(this);}

    public boolean matchesXess(ShaderPackInventory inventory) {
        return XessFgRules.matches(this,inventory);
    }

    public static List<ShaderPackFamily> detect(ShaderPackInventory inventory) {
        var matches=new ArrayList<ShaderPackFamily>();
        for (var family:values()) if(family.matches(inventory)) matches.add(family);
        return matches;
    }

    /** Independent XeSS source-capability matches, without requiring the full family predicates. */
    public static List<XessFgPack> detectXess(ShaderPackInventory inventory) {
        return XessFgRules.detect(inventory);
    }

    /** Closest family identities for diagnostics; zero-match families are omitted. */
    public static List<NearMatch> nearMatches(ShaderPackInventory inventory) {
        var matches=new ArrayList<NearMatch>();
        for (var family:values()) {
            int matched=family.matchedPredicates(inventory);
            if(matched>0)matches.add(new NearMatch(family,matched,family.predicateCount()));
        }
        matches.sort((a,b)->{
            int compared=Double.compare((double)b.matched()/b.total(),(double)a.matched()/a.total());
            return compared!=0?compared:a.family().ordinal()-b.family().ordinal();
        });
        return matches;
    }

    public static ShaderPackFamily byId(String id) {
        for (var family:values()) if(family.id.equals(id)) return family;
        return null;
    }

    public static ShaderPackFamily byXess(XessFgPack pack) {
        for (var family:values()) if(family.xessFg()==pack) return family;
        return null;
    }
}
