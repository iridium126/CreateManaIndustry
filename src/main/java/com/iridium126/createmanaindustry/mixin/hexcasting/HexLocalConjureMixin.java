package com.iridium126.createmanaindustry.mixin.hexcasting;

import at.petrak.hexcasting.client.particles.ConjureParticle;
import com.iridium126.createmanaindustry.client.render.amethystthruster.StormLocalLights;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.TextureSheetParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep native Hex sprites attached too when the GPU redirect is disabled. */
@Mixin(ConjureParticle.class)
abstract class HexLocalConjureMixin extends TextureSheetParticle {
    @Unique private StormLocalLights.Binding cmi$local;

    protected HexLocalConjureMixin(ClientLevel level, double x, double y, double z) {
        super(level,x,y,z);
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void cmi$capture(CallbackInfo ci) {
        cmi$local = StormLocalLights.nativeBinding;
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void cmi$follow(CallbackInfo ci) {
        if (cmi$local == null) return;
        if (cmi$local.body().isRemoved()) { remove(); return; }
        var p = cmi$local.body().logicalPose().transformPosition(cmi$local.point());
        setPos(p.x,p.y,p.z);
    }

    @Override public void render(VertexConsumer buffer, Camera camera, float partial) {
        if (cmi$local != null) {
            if (cmi$local.body().isRemoved()) return;
            var p = cmi$local.body().renderPose(partial).transformPosition(cmi$local.point());
            xo = x = p.x;
            yo = y = p.y;
            zo = z = p.z;
        }
        super.render(buffer,camera,partial);
    }
}
