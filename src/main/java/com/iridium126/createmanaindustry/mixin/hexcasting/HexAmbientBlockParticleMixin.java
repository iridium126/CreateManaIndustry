package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.common.particles.ConjureParticleOptions;
import com.iridium126.createmanaindustry.client.hex.particles.HexAmethystAmbient;
import com.iridium126.createmanaindustry.client.render.amethystthruster.StormLocalLights;
import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.AmethystThrusterBlock;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class HexAmbientBlockParticleMixin {
    @Unique private static final ConjureParticleOptions CMI_AMETHYST_PARTICLE = new ConjureParticleOptions(HexAmethystAmbient.COLOR);
    @Unique private BlockPos.MutableBlockPos cmi$ambientSample;

    @WrapMethod(method = "doAnimateTick")
    private void cmi$withAmbientSample(int x, int y, int z, int range, RandomSource random,
                                       @Nullable Block debugBlock, BlockPos.MutableBlockPos sample,
                                       Operation<Void> original) {
        BlockPos.MutableBlockPos previous = cmi$ambientSample;
        // Vanilla fills this scratch position before invoking the block or Hexcasting's hook.
        cmi$ambientSample = sample;
        try {
            original.call(x, y, z, range, random, debugBlock, sample);
        } finally {
            cmi$ambientSample = previous;
        }
    }

    @Inject(method = "doAnimateTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/Block;animateTick(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"))
    private void cmi$emitThrusterParticles(int x, int y, int z, int range, RandomSource random,
                                           @Nullable Block debugBlock, BlockPos.MutableBlockPos sample,
                                           CallbackInfo ci, @Local BlockState state) {
        if (state.getBlock() instanceof AmethystThrusterBlock) {
            ClientLevel level = (ClientLevel) (Object) this;
            HexAmethystAmbient.emit(sample, random, (px, py, pz) -> level.addParticle(CMI_AMETHYST_PARTICLE, px, py, pz, 0, 0, 0));
        }
    }

    @WrapOperation(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZDDDDDD)V"))
    private void cmi$projectAmbientParticle(LevelRenderer renderer, ParticleOptions options, boolean overrideLimiter,
                                            double x, double y, double z, double vx, double vy, double vz,
                                            Operation<Void> original) {
        if (cmi$ambientSample != null && options instanceof ConjureParticleOptions) {
            ClientLevel level = (ClientLevel) (Object) this;
            // The sampled block owns the emission even when the point is just outside the plot.
            if (Sable.HELPER.getContaining(level, cmi$ambientSample) instanceof ClientSubLevel sub && !sub.isRemoved()) {
                var point = new Vec3(x,y,z);
                if (StormLocalLights.ambient(level,sub,point)) return;
                var pose = sub.logicalPose();
                Vec3 position = pose.transformPosition(new Vec3(x, y, z));
                Vec3 velocity = vx == 0 && vy == 0 && vz == 0 ? Vec3.ZERO : pose.transformNormal(new Vec3(vx, vy, vz));
                var previous = StormLocalLights.nativeBinding;
                StormLocalLights.nativeBinding = new StormLocalLights.Binding(sub,point);
                try {
                    original.call(renderer, options, overrideLimiter, position.x, position.y, position.z,
                            velocity.x, velocity.y, velocity.z);
                } finally {
                    StormLocalLights.nativeBinding = previous;
                }
                return;
            }
        }
        original.call(renderer, options, overrideLimiter, x, y, z, vx, vy, vz);
    }
}
