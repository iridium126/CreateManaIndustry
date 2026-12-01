package com.iridium126.createmanaindustry.mixin.allaystorm.sable;

import com.iridium126.createmanaindustry.CMIBlocks;
import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.GeodeThrusterPlacement;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.GeodeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GeodeFeature.class)
abstract class GeodeFeatureMixin {
    private static final String TARGET = "Lnet/minecraft/world/level/levelgen/feature/GeodeFeature;safeSetBlock("
            + "Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;Ljava/util/function/Predicate;)V";

    @Inject(method = "place", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/core/BlockPos;betweenClosed(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)Ljava/lang/Iterable;"))
    private void cmi$startCrackedGeode(FeaturePlaceContext<GeodeConfiguration> context,
                                      CallbackInfoReturnable<Boolean> callback, @Local(ordinal = 0) boolean cracked,
                                      @Share("cmi$thruster") LocalRef<GeodeThrusterPlacement> placement) {
        var level = context.level();
        if (cracked && CMIBlocks.AMETHYST_THRUSTER != null
                && (level instanceof GeodeThrusterPlacement.FinalTerrain || level.getLevel().dimension() == Level.OVERWORLD)) {
            placement.set(new GeodeThrusterPlacement());
        }
    }

    @WrapOperation(method = "place", at = @At(value = "INVOKE", target = TARGET, ordinal = 0))
    private void cmi$captureCrack(GeodeFeature feature, WorldGenLevel level, BlockPos pos, BlockState state,
                                  Predicate<BlockState> replaceable, Operation<Void> original,
                                  @Share("cmi$thruster") LocalRef<GeodeThrusterPlacement> placement) {
        cmi$capture(feature, level, pos, state, replaceable, original, placement.get(), true);
    }

    @WrapOperation(method = "place", at = {
            @At(value = "INVOKE", target = TARGET, ordinal = 2),
            @At(value = "INVOKE", target = TARGET, ordinal = 3),
            @At(value = "INVOKE", target = TARGET, ordinal = 4),
            @At(value = "INVOKE", target = TARGET, ordinal = 5),
            @At(value = "INVOKE", target = TARGET, ordinal = 6)}, require = 5)
    private void cmi$captureShellAndCrystals(GeodeFeature feature, WorldGenLevel level, BlockPos pos, BlockState state,
                                             Predicate<BlockState> replaceable, Operation<Void> original,
                                             @Share("cmi$thruster") LocalRef<GeodeThrusterPlacement> placement) {
        cmi$capture(feature, level, pos, state, replaceable, original, placement.get(), false);
    }

    private static void cmi$capture(GeodeFeature feature, WorldGenLevel level, BlockPos pos, BlockState state,
                                    Predicate<BlockState> replaceable, Operation<Void> original,
                                    GeodeThrusterPlacement placement, boolean crack) {
        original.call(feature, level, pos, state, placement == null ? replaceable : placement.trackWrite(replaceable));
        if (placement != null) placement.record(level, pos, state, crack);
    }

    @Inject(method = "place", at = @At("RETURN"))
    private void cmi$installThruster(FeaturePlaceContext<GeodeConfiguration> context, CallbackInfoReturnable<Boolean> callback,
                                     @Share("cmi$thruster") LocalRef<GeodeThrusterPlacement> placement) {
        if (callback.getReturnValueZ() && placement.get() != null) placement.get().place(context.level());
    }
}
