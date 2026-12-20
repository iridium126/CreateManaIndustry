package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.particles.engine.ClientFrameCapture;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleBuffers;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.NativeStormSimulation;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormNativeInputs;
import com.iridium126.createmanaindustry.client.particles.interaction.ModelInteractionRuntime;
import com.iridium126.createmanaindustry.infrastructure.output.CMILog;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/** Simulation input ownership, native tick publication and replay into OpenGL. */
final class StormSimulationBridge {
    private StormNativeInputs inputs;
    private boolean recovering;

    void attach(StormNativeInputs next, boolean active) {
        if (inputs != null || active)
            throw new IllegalStateException("Storm input ownership requires an inactive boundary");
        inputs = Objects.requireNonNull(next);
    }

    void detach(StormNativeInputs owner) {
        if (inputs == owner) inputs = null;
    }

    StormNativeInputs inputs() { return inputs; }
    boolean recovering() { return recovering; }
    void resetRecovery() { recovering = false; }

    void replay(StormParticlePort particles) {
        recovering = true;
        if (inputs == null) return;
        inputs.recoverMotions(particles::queueStormMotion);
        inputs.recoverDamage(hit -> ModelInteractionRuntime.INSTANCE.enqueueDamageEntry(
                hit.member(), hit.damage(), hit.kbX(), hit.kbZ(), hit.light(),
                ParticleBuffers.DAMAGE_FLAG_MEMBER | (hit.died() ? ParticleBuffers.DAMAGE_FLAG_DIED : 0)));
    }

    void capture(AllayStormRuntime runtime, long tick, LocalPlayer player, double correctionHz) {
        var target = inputs;
        if (target == null || !target.due()) return;
        var capture = ClientFrameCapture.INSTANCE;
        long start = capture.collecting() ? System.nanoTime() : 0;
        try {
            runtime.tickClock(tick, 0);
            if (runtime.active()) runtime.captureNativeWorld(target);
            boolean eligible = player != null && player.isAlive() && !player.isSpectator();
            var level = Minecraft.getInstance().level;
            target.capture(tick, runtime.generatedMemberCount(), (int)runtime.seed(), runtime.center(),
                    (float)runtime.radius(), runtime.rotPhase(), runtime.convPhase(), runtime.convRate(),
                    runtime.omegaNow(), runtime.timeSec(), AllayStormSpec.MAX_SPEED,
                    eligible ? player : null, eligible ? player.getId() : 0,
                    eligible ? player.position().add(0, .5, 0) : null,
                    level == null ? List.of() : level.players(), correctionHz);
            NativeStormSimulation.prepareCapturedInputs();
            if (start != 0) capture.stormInputCaptured(tick, (System.nanoTime() - start) * 1e-6);
        } catch (RuntimeException | LinkageError failure) {
            target.stop(failure.toString());
            CreateManaIndustry.LOGGER.warn(CMILog.STORM + "Native Storm input timeline stopped", failure);
        }
    }
}
