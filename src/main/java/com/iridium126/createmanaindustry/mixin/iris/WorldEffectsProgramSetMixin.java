package com.iridium126.createmanaindustry.mixin.iris;

import com.iridium126.createmanaindustry.accessor.CMIIrisProgramProperties;
import java.util.function.Function;
import net.irisshaders.iris.shaderpack.ShaderPack;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.properties.ShaderProperties;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ProgramSet.class, remap = false)
abstract class WorldEffectsProgramSetMixin implements CMIIrisProgramProperties {
    @Unique private ShaderProperties cmi$shaderProperties;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void cmi$captureProperties(AbsolutePackPath root, Function<AbsolutePackPath, String> sources,
            ShaderProperties properties, ShaderPack pack, CallbackInfo ci) {
        cmi$shaderProperties = properties;
    }

    @Override
    public ShaderProperties cmi$shaderProperties() { return cmi$shaderProperties; }
}
