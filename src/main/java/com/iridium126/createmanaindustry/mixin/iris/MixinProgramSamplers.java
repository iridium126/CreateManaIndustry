package com.iridium126.createmanaindustry.mixin.iris;

import java.util.Set;

import com.iridium126.createmanaindustry.client.particles.shaderpack.IrisSamplerReservation;

import net.irisshaders.iris.gl.program.ProgramSamplers;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Adds CMI's fixed TBO units while compiling a merged program. */
@Mixin(value = ProgramSamplers.class, remap = false)
public class MixinProgramSamplers {

    @ModifyVariable(method = "builder", at = @At("LOAD"), argsOnly = true)
    private static Set<Integer> createmanaindustry$reserveParticleTboUnits(Set<Integer> reservedTextureUnits) {
        return IrisSamplerReservation.reserveIn(reservedTextureUnits);
    }
}
