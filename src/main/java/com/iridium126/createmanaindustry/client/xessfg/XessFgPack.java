package com.iridium126.createmanaindustry.client.xessfg;

import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import com.iridium126.createmanaindustry.client.xessfg.XessFgCoordinates.Warp;
import java.util.function.Consumer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

/** Screen-space conventions of the local shader pack samples. */
public enum XessFgPack {
    BLISS(XessFgContracts.BLISS),
    BSL(XessFgContracts.BSL),
    COMPLEMENTARY(XessFgContracts.COMPLEMENTARY),
    ITERATION(XessFgContracts.ITERATION),
    ITERATION_RP(XessFgContracts.ITERATION_RP),
    PHOTON(XessFgContracts.PHOTON),
    SILDUR(XessFgContracts.SILDUR),
    SOLAS(XessFgContracts.SOLAS),
    SUNDIAL(XessFgContracts.SUNDIAL);

    public interface Options {
        boolean flag(String key, boolean fallback);
        float number(String key, float fallback);
    }

    private final XessFgContract contract;

    XessFgPack(XessFgContract contract) {
        this.contract=contract;
    }

    public XessFgContract contract(){return contract;}

    public static XessFgPack detect(ShaderPackInventory inventory) {
        var matches=com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackFamily.detectXess(inventory);
        if(matches.size()==1)return matches.getFirst();
        if(matches.size()>1){
            var narrowed=com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackFamily.detect(inventory).stream()
                    .filter(family->family.matchesXess(inventory)).map(family->family.xessFg()).distinct().toList();
            if(narrowed.size()==1)return narrowed.getFirst();
        }
        return null;
    }

    public boolean hasHandDeformation(ShaderPackInventory inventory) {
        return contract.hand().present(inventory);
    }

    boolean zeroJitterOnHand(Options options) {
        return contract.zeroJitter().active(options);
    }

    Consumer<Vector4f> handDeformation(Options options, Matrix4fc projection, Matrix4fc modelView,
                                       Matrix4fc worldView, float time) {
        var hand=contract.hand();
        if (hand.kind()==XessFgContract.HandRule.Kind.SWAY) {
            int index=(int)options.number(hand.option(),hand.optionFallback());
            float strength=index>=0&&index<hand.values().length?hand.values()[index]:hand.valueFallback();
            if (strength == 0) return null;
            float x = strength * (float) Math.sin(time * .86f) / 256;
            float y = strength * (float) Math.cos(time * 1.5f) / 64;
            Matrix4f clip = new Matrix4f(projection).mul(modelView);
            return vertex -> clip.transform(vertex).add(x, y, 0, 0);
        }
        if (hand.kind()!=XessFgContract.HandRule.Kind.WORLD_CURVATURE
                || !options.flag(hand.flag(),hand.flagFallback()) || projection.m22() >= -.5f) return null;
        float radius = options.number(hand.radiusOption(),hand.radiusFallback());
        if (!Float.isFinite(radius) || radius == 0) return null;
        Matrix4f world = new Matrix4f(worldView).invert().mul(modelView);
        Matrix4f clip = new Matrix4f(projection).mul(worldView);
        return vertex -> {
            world.transform(vertex);
            vertex.y -= (vertex.x * vertex.x + vertex.z * vertex.z) / radius;
            clip.transform(vertex);
        };
    }

    public XessFgCoordinates coordinates(Options options, int counter, int width, int height, int fluid,
                                         boolean rain, float time) {
        var c=contract.coordinates();
        boolean taa = options.flag("TAA", true);
        int patternStep=counter&c.stepMask();
        if(patternStep>=c.x().length)return null;
        float x=c.x()[patternStep]/c.divisor(), y=c.y()[patternStep]/c.divisor();
        int flip=counter&7;
        if((c.flipXMask()&(1<<flip))!=0)x=-x;
        if((c.flipYMask()&(1<<flip))!=0)y=-y;
        x*=c.scale();
        y*=c.scale();
        if(c.weight()!=null){
            float weight=c.weight().resolve(options);
            x*=weight;
            y*=weight;
        }
        if(c.alternate()!=null&&options.number(c.alternate().option(),c.alternate().fallback())!=0){
            x=(counter&1)==0?c.alternate().value():0;
            y=c.alternate().value()-x;
        }
        if(c.reject()!=null){
            var reject=c.reject();
            if(reject.numberKey()!=null&&options.number(reject.numberKey(),reject.numberFallback())!=0)return null;
            if(reject.flagKey()!=null&&options.flag(reject.flagKey(),reject.flagFallback()))return null;
            if(reject.alsoFlagKey()!=null&&options.flag(reject.alsoFlagKey(),reject.alsoFlagFallback()))return null;
        }
        float scaleX = 1, scaleY = 1, strength = 0;
        Warp warp = Warp.NONE;
        if(c.scaleRule()!=null&&options.flag(c.scaleRule().flag(),c.scaleRule().fallback())){
            scaleX=scaleY=options.number(c.scaleRule().option(),c.scaleRule().optionDefault());
            if(c.scaleRule().forcesTaa())taa=true;
        }
        int r2Input=counter;
        if(c.fsr()!=null){
            var fsr=c.fsr();
            int index=(int)options.number(fsr.option(),fsr.optionFallback());
            if(index>=0){
                if(index>=fsr.periods().length)return null;
                r2Input=Math.floorMod(counter,fsr.periods()[index]);
                scaleX=(float)Math.floor(width*fsr.scales()[index])/width;
                scaleY=(float)Math.floor(height*fsr.scales()[index])/height;
                taa=true;
            }else{
                r2Input=Math.floorMod(counter,16);
                if(options.flag(fsr.customFlag(),false)){
                    scaleX=options.number(fsr.customX(),fsr.customXDefault())/width;
                    scaleY=options.number(fsr.customY(),fsr.customYDefault())/height;
                    taa=true;
                }
            }
        }
        if(c.r2()!=null){
            var r2=c.r2();
            int input=c.fsr()!=null?r2Input:(r2.stepMod()>0?Math.floorMod(counter,r2.stepMod()):counter);
            if(r2.plusOne())input++;
            float weight=r2.weight(options);
            x=((float)(fraction(.5+input*r2.xCoeff())-.5))*r2.range()*weight;
            y=((float)(fraction(.5+input*r2.yCoeff())-.5))*r2.range()*weight;
            if(r2.yAspect())y*=(float)height/width;
        }
        if(c.warp()!=null){
            var w=c.warp();
            if(w.enableFlag()==null||options.flag(w.enableFlag(),w.enableDefault())){
                switch(w.strength()){
                    case FIXED -> {if(fluid==1){warp=w.fluidWarp();strength=w.factor();}}
                    case FLUID_OPTION -> {if(fluid==1){warp=w.fluidWarp();strength=options.number(w.option(),w.optionFallback())*w.factor();}}
                    case FLUID_SCALE -> {
                        if(rain&&w.rainFlag()!=null&&options.flag(w.rainFlag(),w.rainDefault()))warp=w.rainWarp();
                        else if(fluid!=0)warp=w.fluidWarp();
                        strength=fluid*w.factor();
                    }
                    case OPTION -> {strength=options.number(w.option(),w.optionFallback())*w.factor();if(strength!=0)warp=w.optionWarp();}
                    case NONE -> {}
                }
            }
        }
        if (!(scaleX > 0 && scaleX <= 1 && scaleY > 0 && scaleY <= 1 && Float.isFinite(strength))) return null;
        return new XessFgCoordinates(scaleX, scaleY, taa ? x : 0, taa ? y : 0, warp, time, strength);
    }

    private static double fraction(double value) {
        return value - Math.floor(value);
    }
}
