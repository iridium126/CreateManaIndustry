package com.iridium126.createmanaindustry.mixin.sable;

import com.iridium126.createmanaindustry.client.xessfg.XessFgGpuMotion;
import com.iridium126.createmanaindustry.client.xessfg.XessFgGpuShaderSources;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.shaders.Program;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Program.class)
abstract class VanillaSableMotionProgramMixin {
    @WrapOperation(method = "compileShaderInternal", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/GlStateManager;glShaderSource(ILjava/util/List;)V"))
    private static void cmi$motionSource(int shader, List<String> source, Operation<Void> compile,
                                         @Local(argsOnly = true) Program.Type type,
                                         @Local(argsOnly = true, ordinal = 0) String name) {
        if (type == Program.Type.FRAGMENT && name.contains("rendertype_")
                && (name.endsWith("_solid") || name.endsWith("_cutout") || name.endsWith("_cutout_mipped")
                    || name.endsWith("_translucent")) && XessFgGpuMotion.shaderSupport()) {
            String patched = XessFgGpuShaderSources.sable(String.join("", source));
            if (patched != null) source = List.of(patched);
        }
        compile.call(shader, source);
    }
}
