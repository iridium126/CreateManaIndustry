package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import org.lwjgl.opengl.*;

/** Identity-indexed Storm storage, independent of the shared particle pool's capacity. */
public final class StormIdentityBuffers implements AutoCloseable {
    public static final int LIMIT = 131072;
    private int corrections, members, capacity;
    private boolean motionStorage;

    public void initialize() {
        if (capacity != 0) return;
        int initial=allocate(32);
        try {
            members=allocate(4);
            corrections=initial;
            capacity=1;
        } catch(RuntimeException | Error failure) {com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(initial);throw failure;}
    }

    public void ensureMembers() {
        initialize();
        if (capacity == LIMIT) return;
        int nextCorrections = allocate(32L * LIMIT), nextMembers = 0;
        try {
            nextMembers = allocate(4L * LIMIT);
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(corrections);
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(members);
            corrections = nextCorrections;
            members = nextMembers;
            capacity = LIMIT;
        } catch (RuntimeException | Error failure) {
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(nextCorrections);
            if (nextMembers != 0) com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(nextMembers);
            throw failure;
        }
    }

    private static int allocate(long bytes) {
        int buffer = GL15.glGenBuffers();
        if(buffer==0)throw new IllegalStateException("Storm buffer name allocation failed");
        try {
            GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER, buffer);
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.allocate(GL43.GL_SHADER_STORAGE_BUFFER, bytes, GL15.GL_DYNAMIC_DRAW);
            if(GL32.glGetBufferParameteri64(GL43.GL_SHADER_STORAGE_BUFFER,GL15.GL_BUFFER_SIZE)!=bytes)
                throw new IllegalStateException("Storm buffer storage allocation failed");
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.clearBufferData(GL43.GL_SHADER_STORAGE_BUFFER, GL30.GL_R32UI,
                    GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, (IntBuffer) null);
            return buffer;
        } catch(RuntimeException | Error failure){com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(buffer);throw failure;}
    }

    public int corrections() { initialize(); return corrections; }
    public int members() { initialize(); return members; }

    public void write(int identity, FloatBuffer values) {
        if (identity < 0 || identity >= LIMIT) throw new IllegalArgumentException("Storm identity range");
        ensureMembers();
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER, corrections);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER, identity * 32L, values);
    }

    public void writeMotion(int identity, FloatBuffer values) {
        if (identity < 0 || identity >= LIMIT) throw new IllegalArgumentException("Storm identity range");
        ensureMembers();
        if (!motionStorage) {
            long length = LIMIT * 32L;
            int grown = allocate(length * 2);
            org.lwjgl.opengl.GL45.glCopyNamedBufferSubData(corrections, grown, 0, 0, length);
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(corrections);
            corrections = grown;
            motionStorage = true;
        }
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER, corrections);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(
                GL43.GL_SHADER_STORAGE_BUFFER, (LIMIT + identity) * 32L, values);
    }

    public void clearMembers() {
        if (members == 0) return;
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.memoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER, members);
        com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands.clearBufferData(GL43.GL_SHADER_STORAGE_BUFFER, GL30.GL_R32UI,
                GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, (IntBuffer) null);
    }

    @Override public void close() {
        if (corrections != 0) com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(corrections);
        if (members != 0) com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames.delete(members);
        corrections = members = capacity = 0;
        motionStorage = false;
    }
}
