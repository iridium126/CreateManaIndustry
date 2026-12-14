package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.allaystorm.StarfallGpuBuffers;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL43;

/** Publish gathering and completion after motion, without changing trajectories. */
public final class DomeAudit {
    private DomeAudit() {}

    public static void run(int program, int original, int previous, int pool, int counter,
                           float time, float dt, StarfallGpuBuffers stars) {
        run(program, original, previous, pool, counter, time, dt, stars, 0,
                GL11.glGetInteger(GL43.GL_DISPATCH_INDIRECT_BUFFER_BINDING));
    }

    static void run(int program, int original, int previous, int pool, int counter,
                    float time, float dt, StarfallGpuBuffers stars, int roster, int dispatch) {
        if (!stars.hasDome() || !stars.domeReady()) return;
        stars.bind(program, true);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, original);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, pool);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, counter);
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, 14, previous);
        if (roster != 0) GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, ParticleBuffers.POPULATION_READ_BB, roster);
        GpuUniforms.setIntUniform(program, "uCandidateStormRoster", roster != 0 ? 1 : 0);
        GpuUniforms.uniform1f(program, GpuUniforms.loc(program, "uTimeSec"), time);
        GpuUniforms.uniform1f(program, GpuUniforms.loc(program, "uDt"), dt);
        GpuBindings.program(program);
        int mode = GpuUniforms.loc(program, "uMode");
        GpuUniforms.uniform1ui(program, mode, 1);
        ParticleDiagnostics.INSTANCE.call();
        GpuReplayCommands.dispatchCompute(1, 1, 1);
        GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL43.GL_COMMAND_BARRIER_BIT);
        GpuBindings.bind(GL43.GL_DISPATCH_INDIRECT_BUFFER, stars.candidateStateBuffer());
        try {
            GpuUniforms.uniform1ui(program, mode, 0);
            ParticleDiagnostics.INSTANCE.call();
            GpuReplayCommands.dispatchComputeIndirect(StarfallGpuBuffers.DOME_AUDIT_ARGS * 4L);
        } finally {
            GpuBindings.bind(GL43.GL_DISPATCH_INDIRECT_BUFFER, dispatch);
        }
        GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        GpuUniforms.uniform1ui(program, mode, 2);
        ParticleDiagnostics.INSTANCE.call();
        GpuReplayCommands.dispatchCompute(4, 1, 1);
        GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL43.GL_BUFFER_UPDATE_BARRIER_BIT);
    }
}
