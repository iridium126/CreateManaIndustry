package com.iridium126.createmanaindustry.client.allaystorm;

/**
 * Full render-thread surface required by Storm. Callers depend on the smallest
 * capability they need ({@link StormEmitterPort}, {@link StormFeedbackPort},
 * {@link StormInteractionPort}); the engine implements this composite once,
 * without an adapter. Emitter slots stay opaque integers, and pool/program
 * tables never escape this boundary.
 */
public interface StormParticlePort extends StormEmitterPort, StormFeedbackPort, StormInteractionPort {
}
