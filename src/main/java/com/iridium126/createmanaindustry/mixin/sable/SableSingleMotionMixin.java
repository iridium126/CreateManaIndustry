package com.iridium126.createmanaindustry.mixin.sable;

import com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.ryanhcode.sable.platform.SableSubLevelRenderPlatform;
import dev.ryanhcode.sable.sublevel.render.vanilla.VanillaSingleSubLevelRenderData;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import dev.ryanhcode.sable.sublevel.render.vanilla.SingleBlockSubLevelWrapper;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = VanillaSingleSubLevelRenderData.class, remap = false)
abstract class SableSingleMotionMixin {
    @WrapOperation(method = "renderSingleBlock", at = @At(value = "INVOKE",
            target = "Ldev/ryanhcode/sable/platform/SableSubLevelRenderPlatform;tesselateBlock(Ldev/ryanhcode/sable/sublevel/render/vanilla/SingleBlockSubLevelWrapper;Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/util/RandomSource;JILnet/minecraft/client/renderer/RenderType;)V"))
    private void cmi$singleMesh(SableSubLevelRenderPlatform platform, SingleBlockSubLevelWrapper world, BakedModel model,
                                BlockState state, BlockPos pos, PoseStack stack, VertexConsumer consumer,
                                RandomSource random, long seed, int overlay, RenderType layer, Operation<Void> draw) {
        var motion = consumer;
        if (XessFgRuntime.acceptsSableMotion()) {
            motion = XessFgRuntime.sableBlockMotion(consumer, this,
                    new com.iridium126.createmanaindustry.client.xessfg.SableMotion.SingleGeometry(state, model, layer, pos),
                    layer == RenderType.translucent());
        }
        draw.call(platform, world, model, state, pos, stack, motion, random, seed, overlay, layer);
    }

}
