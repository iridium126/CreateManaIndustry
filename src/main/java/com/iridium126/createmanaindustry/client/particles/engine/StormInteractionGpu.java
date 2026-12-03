package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReadbackBuffer;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderCompiler;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Request;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Samples;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL45;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;

import static com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.MAX_RECORDS;
import static com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.MAX_REGIONS;

/** Reads the unculled committed pool, including OptiX and DXR's native position/velocity projection. */
final class StormInteractionGpu implements AutoCloseable {
    private static final int HEADER = MAX_REGIONS * Integer.BYTES;
    private static final int STRIDE = 8 * Float.BYTES;
    private static final int BYTES = HEADER + MAX_RECORDS * STRIDE;
    private static final int MAX_IN_FLIGHT = 4;
    private record Work(Request request, long received) {}
    private static final class Slot {
        final GpuReadbackBuffer result = new GpuReadbackBuffer(BYTES);
        Request request;
        long epoch, tick, revision, activation, fence;
    }

    private final ArrayDeque<Work> requested = new ArrayDeque<>();
    private final ArrayDeque<Slot> submitted = new ArrayDeque<>(), available = new ArrayDeque<>();
    private final ByteBuffer data = BufferUtils.createByteBuffer(BYTES);
    private int program;
    private StormIdentity presence;
    private long lastPresence;
    private long activation;
    private final java.util.LinkedHashSet<Integer> localWanted = new java.util.LinkedHashSet<>();
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<LocalPose> localPoses =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();
    private record LocalPose(Sample sample, long tick) {}
    private long localTick = Long.MIN_VALUE;

    Sample localPose(int member, long now) {
        if (localWanted.size() < MAX_RECORDS) localWanted.add(member);
        var pose = localPoses.get(member);
        return pose != null && now - pose.tick <= 6 ? pose.sample : null;
    }

    void invalidateActivation() {
        activation++;
        presence = null;
        requested.clear();
        localWanted.clear();
        localPoses.clear();
        localTick = Long.MIN_VALUE;
    }

    void invalidateProgram() {
        GpuPrograms.delete(program);
        program = 0;
    }

    void request(Request request) {
        var level = Minecraft.getInstance().level;
        if (level == null || !request.storm().equals(AllayStormRuntime.INSTANCE.identity())) return;
        if (requested.size() == MAX_IN_FLIGHT) requested.removeFirst();
        requested.addLast(new Work(request, level.getGameTime()));
    }

    void capture(ParticleBuffers gpu, int counter, long generation, long tick, long revision, long now) {
        var identity = AllayStormRuntime.INSTANCE.identity();
        if (identity == null || now - tick > 6) return;
        if (!identity.equals(presence) || now - lastPresence >= 20 || now < lastPresence) {
            PacketDistributor.sendToServer(new StormInteractionPackets.Active(identity));
            presence = identity;
            lastPresence = now;
        }
        while (!requested.isEmpty() && submitted.size() < MAX_IN_FLIGHT) {
            var work = requested.removeFirst();
            var request = work.request;
            if (now - work.received > 6 || now - tick > 6 || !request.storm().equals(AllayStormRuntime.INSTANCE.identity()))
                continue;
            dispatch(gpu, counter, generation, tick, revision, request);
        }
        if (localTick != tick && !localWanted.isEmpty() && submitted.size() < MAX_IN_FLIGHT) {
            localTick = tick;
            localPoses.values().removeIf(pose -> now - pose.tick > 6);
            var members = new ArrayList<Integer>(MAX_REGIONS);
            for (var it = localWanted.iterator(); it.hasNext() && members.size() < MAX_REGIONS;) {
                members.add(it.next());
                it.remove();
            }
            dispatch(gpu, counter, generation, tick, revision, new Request(identity, 0, 1, java.util.List.of(), members));
        }
    }

    private void dispatch(ParticleBuffers gpu, int counter, long generation, long tick, long revision, Request request) {
        if (program == 0) program = GpuShaderCompiler.compute("storm interaction sampling", "#version 450 core\n"
                + ParticlePrograms.commonPrelude() + ParticlePrograms.loadParticlePlain("storm_interaction.comp"));
        var slot = available.pollFirst();
        if (slot == null) slot = new Slot();
        int target = slot.result.id();
        try {
            GL45.glClearNamedBufferSubData(target, GL30.GL_R32UI, 0, HEADER, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, (IntBuffer) null);
            GpuBindings.program(program);
            gpu.bindParticleRead(ParticleBuffers.PARTICLE_BB_READ);
            gpu.bindCounter(ParticleBuffers.COUNTER_BB, counter);
            gpu.bindEmitters(ParticleBuffers.EMITTER_BB);
            gpu.bindPopulationRead(program, false, generation);
            GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, ParticleBuffers.STORMPOS_BB, target);
            GpuUniforms.setIntUniform(program, "uRegions", request.regions().size());
            GpuUniforms.setIntUniform(program, "uMembers", request.members().size());
            GpuUniforms.setIntUniform(program, "uPerRegion", request.perRegion());
            for (int i = 0; i < request.members().size(); i++)
                GpuUniforms.setIntUniform(program, "uMember[" + i + "]", request.members().get(i));
            for (int i = 0; i < request.regions().size(); i++) {
                var b = request.regions().get(i);
                GpuUniforms.setFloatUniform(program, "uMin[" + i + "]", (float) b.minX, (float) b.minY, (float) b.minZ);
                GpuUniforms.setFloatUniform(program, "uMax[" + i + "]", (float) b.maxX, (float) b.maxY, (float) b.maxZ);
            }
            gpu.bindDispatch();
            gpu.dispatch(ParticleBuffers.STORM_DISPATCH);
            GpuReplayCommands.memoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
            slot.fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            if (slot.fence == 0) throw new IllegalStateException("Storm interaction sample fence unavailable");
            slot.request = request;
            slot.tick = tick;
            slot.epoch = gpu.identityEpoch();
            slot.activation = activation;
            slot.revision = revision;
            submitted.addLast(slot);
        } catch (RuntimeException | LinkageError failure) {
            slot.result.close();
            throw failure;
        }
    }

    void poll(long epoch) {
        while (!submitted.isEmpty()) {
            var slot = submitted.getFirst();
            int status = GL32.glClientWaitSync(slot.fence, 0, 0);
            if (status == GL32.GL_TIMEOUT_EXPIRED) return;
            submitted.removeFirst();
            GL32.glDeleteSync(slot.fence);
            if (status == GL32.GL_WAIT_FAILED) {
                slot.result.close();
                continue;
            }
            if (slot.epoch == epoch && slot.activation == activation && slot.request.storm().equals(AllayStormRuntime.INSTANCE.identity()))
                send(slot);
            slot.request = null;
            available.addLast(slot);
        }
    }

    private void send(Slot slot) {
        var level = Minecraft.getInstance().level;
        if (level == null || level.getGameTime() - slot.tick > 6) return;
        data.clear();
        slot.result.readCompleted(0, HEADER, data);
        int cap = slot.request.perRegion();
        var samples = new ArrayList<Sample>();
        var seen = new IntOpenHashSet();
        int complete = 0;
        for (int i = 0; i < slot.request.slots(); i++) {
            int reported = data.getInt(i * Integer.BYTES);
            if (reported <= cap) complete |= 1 << i;
            int count = Math.clamp(reported, 0, cap);
            if (count == 0) continue;
            data.position(HEADER);
            slot.result.readCompleted(HEADER + i * cap * STRIDE, count * STRIDE, data);
            for (int j = 0; j < count; j++) {
                int offset = HEADER + j * STRIDE;
                int member = data.getInt(offset);
                if (seen.add(member)) samples.add(new Sample(member, vec(offset + 4), vec(offset + 16)));
            }
        }
        if (slot.request.sequence() == 0) {
            for (var sample : samples) localPoses.put(sample.member(), new LocalPose(sample, slot.tick));
        } else {
            PacketDistributor.sendToServer(new Samples(slot.request.storm(), slot.request.sequence(), slot.tick, slot.revision, complete, samples));
        }
    }

    private Vec3 vec(int offset) {
        return new Vec3(data.getFloat(offset), data.getFloat(offset + 4), data.getFloat(offset + 8));
    }

    @Override public void close() {
        for (var slot : submitted) {
            GL32.glDeleteSync(slot.fence);
            slot.result.close();
        }
        for (var slot : available) slot.result.close();
        submitted.clear();
        available.clear();
        invalidateActivation();
        invalidateProgram();
    }
}
