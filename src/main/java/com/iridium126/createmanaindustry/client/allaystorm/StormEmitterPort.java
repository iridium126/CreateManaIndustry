package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.particles.emitter.EmitterSpec;
import net.minecraft.world.phys.Vec3;

/** Render-thread emitter admission and per-frame header writes. */
public interface StormEmitterPort {
    boolean initialized();
    void invalidateParticleIdentities();
    int ensureEmitter(EmitterSpec spec);
    float ensurePoofEmitter();
    void header(int emitter, float[] words);
    void clearMembers();
    void prepareAppearance(Vec3 center);
}
