package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.allaystorm.StormParticlePort;

/**
 * Engine-owned binding for Storm's narrow port. Business code depends on
 * {@link StormParticlePort} only; the concrete runtime is named here.
 */
public final class StormParticlePorts {
    private StormParticlePorts() {
    }

    public static StormParticlePort engine() {
        return ParticleRuntime.INSTANCE;
    }
}
