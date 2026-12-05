package com.iridium126.createmanaindustry.mixin.sable;

import com.iridium126.createmanaindustry.client.dlss.DlssRuntime;
import com.iridium126.createmanaindustry.client.xessfg.SableMotion;
import com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.ryanhcode.sable.sublevel.render.vanilla.VanillaChunkedSubLevelRenderData;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = VanillaChunkedSubLevelRenderData.class, remap = false)
abstract class SableChunkMotionMixin {
    @Unique private SableMotion.Capture cmi$capture;
    @Unique private ShaderInstance cmi$shader;
    @Unique private RenderType cmi$layer;

    @WrapMethod(method = "renderChunkedSubLevel")
    private void cmi$capturePose(RenderType layer, ShaderInstance shader, Matrix4f view,
                                 double x, double y, double z, Operation<Void> original) {
        if (!XessFgRuntime.acceptsSableMotion()) {
            original.call(layer, shader, view, x, y, z);
            return;
        }
        var level = ((VanillaChunkedSubLevelRenderData) (Object) this).getSubLevel();
        var pose = level.renderPose();
        cmi$capture = SableMotion.capture(level, pose.position(), pose.rotationPoint(),
                new Quaternionf(pose.orientation()), view,
                DlssRuntime.stableProjection(RenderSystem.getProjectionMatrix()), x, y, z);
        cmi$shader = shader;
        cmi$layer = layer;
        try {
            original.call(layer, shader, view, x, y, z);
        } finally {
            if (cmi$capture != null) SableMotion.disable(shader.getId());
            cmi$capture = null;
            cmi$shader = null;
            cmi$layer = null;
        }
    }

    @WrapOperation(method = "renderChunkedSubLevel", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;draw()V", remap = false))
    private void cmi$mesh(VertexBuffer buffer, Operation<Void> draw,
                          @Local SectionRenderDispatcher.RenderSection section) {
        if (cmi$capture != null) SableMotion.mesh(cmi$capture, cmi$shader.getId(), section.getOrigin(), cmi$layer,
                section.getCompiled(), cmi$layer == RenderType.translucent());
        draw.call(buffer);
    }
}
