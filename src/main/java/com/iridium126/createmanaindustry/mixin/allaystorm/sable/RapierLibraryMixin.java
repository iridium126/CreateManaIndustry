package com.iridium126.createmanaindustry.mixin.allaystorm.sable;

import com.iridium126.createmanaindustry.content.allaystorm.StormGeodeNative;
import java.lang.invoke.MethodHandles;
import java.nio.file.Path;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "dev.ryanhcode.sable.physics.impl.rapier.Rapier3D", remap = false)
abstract class RapierLibraryMixin {
    @Shadow @Final private static Path NATIVE_DIR;
    @Shadow @Final public static String NATIVE_NAME;

    // Sable normally deletes the old DLL before extraction. Windows refuses
    // that operation while another JVM still has the same image mapped.
    @Inject(method = "loadLibrary()V", at = @At("HEAD"), cancellable = true)
    private static void cmi$reuseRapier(CallbackInfo callback) {
        var cached = StormGeodeNative.verifiedRapier(MethodHandles.lookup().lookupClass(), NATIVE_DIR, NATIVE_NAME);
        if (cached != null) {
            System.load(cached.toString());
            callback.cancel();
        }
    }
}
