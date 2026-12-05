package com.iridium126.createmanaindustry.mixin.voxy;

import com.iridium126.createmanaindustry.client.dimension.lod.voxy.AllvrVoxyClientIngest;
import com.iridium126.createmanaindustry.client.dimension.render.sodium.AllvrSodiumBridge;
import com.iridium126.createmanaindustry.client.render.scene.WorldFrameInputs;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import me.cortex.voxy.client.core.NormalRenderPipeline;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.post.FullscreenBlit;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static org.lwjgl.opengl.GL45.*;

@Mixin(value = NormalRenderPipeline.class, remap = false)
abstract class VoxyNormalDepthMixin {
    @Unique private int cmi$opaque, cmi$width, cmi$height, cmi$format;
    @Unique private boolean cmi$ready;

    @Inject(method = "postOpaquePreTranslucent", at = @At("RETURN"))
    private void cmi$opaqueBeforeTranslucency(Viewport<?> view, int framebuffer, CallbackInfo info) {
        cmi$ready = false;
        if (!WorldFrameInputs.INSTANCE.needsFar(false)) return;
        var levelRenderer = Minecraft.getInstance().gameRenderer;
        if (levelRenderer.getRenderDistance() > com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd()) return;
        var pipeline = (NormalRenderPipeline) (Object) this;
        int depth = pipeline.fb.getDepthTex().id;
        int format = glGetTextureLevelParameteri(depth, 0, GL_TEXTURE_INTERNAL_FORMAT);
        if (cmi$opaque == 0 || cmi$width != view.width || cmi$height != view.height || cmi$format != format) {
            cmi$release();
            cmi$width = view.width;
            cmi$height = view.height;
            cmi$format = format;
            cmi$opaque = glCreateTextures(GL_TEXTURE_2D);
            glTextureStorage2D(cmi$opaque, 1, format, view.width, view.height);
            glTextureParameteri(cmi$opaque, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTextureParameteri(cmi$opaque, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        }
        glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT | GL_TEXTURE_UPDATE_BARRIER_BIT);
        glCopyImageSubData(depth, GL_TEXTURE_2D, 0, 0, 0, 0, cmi$opaque, GL_TEXTURE_2D, 0, 0, 0, 0,
                view.width, view.height, 1);
        cmi$ready = true;
    }

    @WrapOperation(method = "finish", at = @At(value = "INVOKE",
            target = "Lme/cortex/voxy/client/core/AbstractRenderPipeline;transformBlitDepth(Lme/cortex/voxy/client/core/rendering/post/FullscreenBlit;IILme/cortex/voxy/client/core/rendering/Viewport;Lorg/joml/Matrix4f;)V"))
    private void cmi$publishVisibleDepth(FullscreenBlit shader, int depth, int framebuffer, Viewport<?> view,
                                         Matrix4f target, Operation<Void> original) {
        original.call(shader, depth, framebuffer, view, target);
        if (!cmi$ready) return;
        var pipeline = (NormalRenderPipeline) (Object) this;
        var level = Minecraft.getInstance().level;
        WorldFrameInputs.INSTANCE.far(cmi$opaque, depth, view.width, view.height, view.projection, view.modelView,
                new Vec3(view.cameraX, view.cameraY, view.cameraZ), pipeline.properties.isReverseZ(),
                pipeline.properties.isZero2One(), AllvrVoxyClientIngest.activeSlabId(level),
                AllvrSodiumBridge.window().epoch(), false, true, 0, 0, 0, pipeline);
    }

    @Inject(method = "free", at = @At("HEAD"))
    private void cmi$free(CallbackInfo info) { cmi$release(); }

    @Unique
    private void cmi$release() {
        if (cmi$opaque != 0) glDeleteTextures(cmi$opaque);
        cmi$opaque = 0;
        cmi$ready = false;
    }
}
