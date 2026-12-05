package com.iridium126.createmanaindustry.client.dlss;

import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormGpuDevices;
import com.iridium126.createmanaindustry.client.gpu.state.GpuGlErrors;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectWin32.*;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.EXTSemaphoreWin32.*;
import static org.lwjgl.opengl.GL45.*;
import static org.lwjgl.system.MemoryUtil.memAddress;

/** Same-adapter DXR queries. GL producers mark uncovered rays with a negative minimum distance. */
final class IterationRpDxr implements AutoCloseable {
    static final int MAX_RAYS = 64 * 65535;
    static final int SEGMENT_BYTES = 32, HIT_BYTES = 16;
    private long device;
    private final RaySlot[] raySlots = new RaySlot[3];
    private int nextSlot;
    private long nextToken = 1;

    private static final class RaySlot implements AutoCloseable {
        final int index, capacity;
        private int rays, hits, published, evaluated;

        RaySlot(long device, int index, int capacity) {
            this.index = index;
            this.capacity = capacity;
            long[] handles = new long[6];
            exportRaySlot(device, index, capacity, handles);
            try {
                GpuGlErrors.begin("Importing shared IterationRP DXR buffers");
                rays = importBuffer(handles[0], handles[4], (long) capacity * SEGMENT_BYTES + 16);
                hits = importBuffer(handles[1], handles[5], (long) capacity * HIT_BYTES);
                published = glGenSemaphoresEXT();
                evaluated = glGenSemaphoresEXT();
                glImportSemaphoreWin32HandleEXT(published, GL_HANDLE_TYPE_D3D12_FENCE_EXT, handles[2]);
                glImportSemaphoreWin32HandleEXT(evaluated, GL_HANDLE_TYPE_D3D12_FENCE_EXT, handles[3]);
                GpuGlErrors.check("Importing shared IterationRP DXR buffers");
            } catch (RuntimeException | LinkageError failure) {
                close();
                throw failure;
            } finally {
                for (int i = 0; i < 4; i++) DlssNative.closeHandle(handles[i]);
            }
        }

        private static int importBuffer(long handle, long allocation, long bytes) {
            int memory = glCreateMemoryObjectsEXT();
            int buffer = glCreateBuffers();
            try {
                glMemoryObjectParameteriEXT(memory, GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE);
                glImportMemoryWin32HandleEXT(memory, allocation, GL_HANDLE_TYPE_D3D12_RESOURCE_EXT, handle);
                glNamedBufferStorageMemEXT(buffer, bytes, memory, 0);
                GpuGlErrors.check("Importing IterationRP DXR buffer storage");
                return buffer;
            } catch (RuntimeException | LinkageError failure) {
                glDeleteBuffers(buffer);
                throw failure;
            } finally {
                glDeleteMemoryObjectsEXT(memory);
            }
        }

        void trace(long device, int count, long token, boolean indirect) {
            try (var stack = MemoryStack.stackPush()) {
                long buffers = memAddress(stack.ints(rays, hits));
                GpuGlErrors.begin("Submitting shared IterationRP DXR rays");
                glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
                glSemaphoreParameterui64EXT(published, GL_D3D12_FENCE_VALUE_EXT, token);
                nglSignalSemaphoreEXT(published, 2, buffers, 0, 0, 0);
                glFlush();
                GpuGlErrors.check("Publishing IterationRP DXR ray segments");
                traceSharedRays(device, index, count, token, indirect);
                glSemaphoreParameterui64EXT(evaluated, GL_D3D12_FENCE_VALUE_EXT, token);
                nglWaitSemaphoreEXT(evaluated, 2, buffers, 0, 0, 0);
                GpuGlErrors.check("Acquiring IterationRP DXR hits");
            }
        }

        @Override public void close() {
            if (rays != 0) glDeleteBuffers(rays);
            if (hits != 0) glDeleteBuffers(hits);
            if (published != 0) glDeleteSemaphoresEXT(published);
            if (evaluated != 0) glDeleteSemaphoresEXT(evaluated);
        }
    }

    record Batch(int rays, int hits) {}

    @FunctionalInterface interface EmitRays { void write(int segments); }

    IterationRpDxr(Path gameDir, long luid) throws IOException {
        this(gameDir, luid, false);
    }

    IterationRpDxr(Path gameDir, long luid, boolean compactBlas) throws IOException {
        DlssNative.load(gameDir);
        device = open(luid, compactBlas);
    }

    private long handle() {
        if (device == 0) throw new IllegalStateException("IterationRP DXR recorder is closed");
        return device;
    }

    /** Vertices are chunk-local, triangles are consecutive, and the transform has three row-major float4s. */
    void update(int id, long revision, float[] vertices, float[] transform) {
        update(handle(), id, revision, vertices, transform);
    }

    void remove(int id) { remove(handle(), id); }

    void trace(ByteBuffer segments, ByteBuffer hits, int count, double[] metrics) {
        trace(handle(), segments.slice(), hits.slice(), count, metrics);
    }

    boolean sharedSupported() {
        return DlssInterop.supported() && GL.getCapabilities().glNamedBufferStorageMemEXT != 0;
    }

    void allocateRaySlots(int count) {
        if (!sharedSupported() || count < 1 || count > MAX_RAYS)
            throw new IllegalArgumentException("IterationRP DXR shared ray capacity unavailable");
        long handle = handle();
        for (int i = 0; i < raySlots.length; i++) raySlots[i] = new RaySlot(handle, i, count);
    }

    /** Returns the GPU hit buffer, or zero if the recorder has no free slot or current geometry. */
    int traceShared(int count, EmitRays producer) {
        int slot = availableRaySlot(count);
        return slot < 0 ? 0 : traceShared(slot, count, producer);
    }

    int availableRaySlot(int count) {
        long handle = handle();
        for (int offset = 0; offset < raySlots.length; offset++) {
            int index = (nextSlot + offset) % raySlots.length;
            RaySlot slot = raySlots[index];
            if (slot != null && count <= slot.capacity && sharedRaysAvailable(handle, index)) return index;
        }
        return -1;
    }

    int traceShared(int index, int count, EmitRays producer) {
        return traceBatch(index, count, producer, false).hits;
    }

    Batch traceCompact(int slot, int capacity, EmitRays producer) {
        return traceBatch(slot, capacity, producer, true);
    }

    private Batch traceBatch(int index, int count, EmitRays producer, boolean indirect) {
        RaySlot slot = raySlots[index];
        if (indirect) glNamedBufferSubData(slot.rays, (long) slot.capacity * SEGMENT_BYTES, new int[]{0, 1, 1, 0});
        producer.write(slot.rays);
        slot.trace(handle(), count, ++nextToken, indirect);
        nextSlot = (index + 1) % raySlots.length;
        return new Batch(slot.rays, slot.hits);
    }

    static String report(Path gameDir) throws IOException {
        var adapter = StormGpuDevices.renderAdapter();
        if (adapter.luid() == 0 || adapter.nodes() != 1) return "OpenGL adapter LUID unavailable";
        DlssNative.load(gameDir);
        int caps = capabilities(adapter.luid());
        int tier = caps & 0xff;
        return "DXR " + (tier == 0 ? "unavailable" : (tier / 10) + "." + (tier % 10))
                + ", SER " + capability(caps, 0) + ", Opacity MicroMaps " + capability(caps, 1)
                + ", cluster operations " + capability(caps, 2);
    }

    private static String capability(int caps, int feature) {
        if ((caps & (1 << (16 + feature))) == 0) return "unknown";
        return (caps & (1 << (8 + feature))) == 0 ? "unsupported" : "supported";
    }

    @Override
    public void close() {
        if (device != 0) close(device);
        device = 0;
        for (int i = 0; i < raySlots.length; i++) {
            if (raySlots[i] != null) raySlots[i].close();
            raySlots[i] = null;
        }
    }

    private static native int capabilities(long luid);
    private static native long open(long luid, boolean compactBlas);
    private static native void update(long device, int id, long revision, float[] vertices, float[] transform);
    private static native void remove(long device, int id);
    private static native void trace(long device, ByteBuffer segments, ByteBuffer hits, int count, double[] metrics);
    private static native void exportRaySlot(long device, int index, int count, long[] handles);
    private static native boolean sharedRaysAvailable(long device, int index);
    private static native void traceSharedRays(long device, int index, int count, long token, boolean indirect);
    private static native void close(long device);
}
