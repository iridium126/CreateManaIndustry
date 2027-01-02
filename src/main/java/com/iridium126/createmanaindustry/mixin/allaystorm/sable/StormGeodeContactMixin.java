package com.iridium126.createmanaindustry.mixin.allaystorm.sable;

import com.iridium126.createmanaindustry.content.allaystorm.StormSableBodies;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "dev.ryanhcode.sable.physics.impl.rapier.RapierPhysicsPipeline", remap = false)
abstract class StormGeodeContactMixin {
    @Shadow @Final private Int2ObjectMap<ServerSubLevel> activeSubLevels;

    @Inject(method = "add(Ldev/ryanhcode/sable/sublevel/ServerSubLevel;Ldev/ryanhcode/sable/companion/math/Pose3dc;)V",
            at = @At("RETURN"))
    private void cmi$restoreTerrainFilter(ServerSubLevel sub, Pose3dc pose, CallbackInfo callback) {
        StormSableBodies.restoreTerrainFilter(sub);
    }

    @WrapOperation(method = "processCollisionEffects", at = @At(value = "INVOKE",
            target = "Ldev/ryanhcode/sable/physics/impl/rapier/Rapier3D;clearCollisions(J)[D"))
    private double[] cmi$geodeContacts(long scene, Operation<double[]> original) {
        double[] contacts = original.call(scene);
        for (int offset = 0; offset + 14 < contacts.length; offset += 15) {
            int first = (int) contacts[offset];
            int second = (int) contacts[offset + 1];
            int id = first == -1 ? second : second == -1 ? first : -1;
            if (id == -1) continue;
            ServerSubLevel body = activeSubLevels.get(id);
            int point = offset + (first == -1 ? 12 : 9);
            if (body != null) StormSableBodies.observeContacts(body, contacts[point], contacts[point + 1], contacts[point + 2]);
        }
        return contacts;
    }
}

