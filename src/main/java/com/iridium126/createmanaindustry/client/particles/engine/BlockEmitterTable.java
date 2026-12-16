package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;

import java.nio.FloatBuffer;
import java.util.BitSet;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

/** Render/client-thread owned resident table. No GL calls from world callbacks. */
public final class BlockEmitterTable {
    public static final BlockEmitterTable INSTANCE=new BlockEmitterTable();
    public static final int CAPACITY = 262140;
    private static final int WORDS = 12;
    public static final int STRIDE = WORDS * Float.BYTES;
    private FloatBuffer staging = BufferUtils.createFloatBuffer(0);
    private final com.iridium126.createmanaindustry.client.gpu.buffer.GpuGrowingBuffer storage =
            new com.iridium126.createmanaindustry.client.gpu.buffer.GpuGrowingBuffer();
    private final BitSet dirty = new BitSet();
    private final BitSet occupied = new BitSet();
    private int highWater;
    private int nextFree;
    private int buffer;
    private float maxRate;

    public int add(double x, double y, double z, float rate, int spec, float radius) {
        int slot = occupied.nextClearBit(nextFree);
        if (slot >= CAPACITY) return -1;
        ensureStaging(slot + 1);
        occupied.set(slot);
        nextFree = slot + 1;
        highWater = Math.max(highWater, slot + 1);
        maxRate = Math.max(maxRate, rate);
        int b = slot * WORDS;
        // Keep the phase GPU-owned across origin changes. The integer cell is stored as raw bits.
        int ix=(int)Math.floor(x), iy=(int)Math.floor(y), iz=(int)Math.floor(z);
        staging.put(b, (float)(x-ix)).put(b+1, (float)(y-iy)).put(b+2, (float)(z-iz)).put(b+3,rate);
        staging.put(b+8, Float.intBitsToFloat(ix)).put(b+9, Float.intBitsToFloat(iy))
                .put(b+10, Float.intBitsToFloat(iz)).put(b+11,0);
        // Deterministic stagger prevents all low-rate emitters firing together.
        staging.put(b + 4, spec).put(b + 5, ((slot * 0x9e3779b9) >>> 8) * 0x1.0p-24f)
                .put(b + 6, radius).put(b + 7, 0f);
        dirty.set(slot);
        return slot;
    }

    public void remove(int slot) {
        if (slot < 0 || !occupied.get(slot)) return;
        occupied.clear(slot);
        nextFree = Math.min(nextFree, slot);
        staging.put(slot * WORDS + 3, 0f);
        dirty.set(slot);
        if (slot + 1 == highWater) highWater = occupied.length();
    }

    public int size() { return occupied.cardinality(); }
    public int dispatchSize() { return highWater; }

    private void ensureStaging(int records) {
        if (records <= staging.capacity() / WORDS) return;
        int capacity = Math.min(CAPACITY, Math.max(16, Integer.highestOneBit(records - 1) * 2));
        FloatBuffer next = BufferUtils.createFloatBuffer(capacity * WORDS);
        next.put(staging.clear()).clear();
        staging = next;
    }

    /** Conservative spawn bound, without a GPU readback or per-emitter CPU loop. */
    public int spawnBound(float dt, double scale, int capacity) {
        if (dt <= 0 || scale <= 0 || highWater == 0) return 0;
        // Include the fractional accumulator and float rounding at an integer
        // boundary; this must bound every particle the GPU can append.
        float step = maxRate * (dt * (float) scale);
        return (int) Math.min(capacity, (long) highWater * ((long) Math.floor(step) + 1));
    }

    public void uploadAndBind() {
        // GPU copy preserves accumulated fractional phases, including clean source rows.
        buffer = storage.ensure((long) highWater * WORDS * 4);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER, buffer);
        // Contiguous edits become one upload; unchanged GPU phase words survive.
        for (int start = dirty.nextSetBit(0); start >= 0 && start < highWater;) {
            int end = Math.min(highWater, dirty.nextClearBit(start));
            staging.limit(end * WORDS).position(start * WORDS);
            com.iridium126.createmanaindustry.client.gpu.buffer.GpuTransfers.upload(GL43.GL_SHADER_STORAGE_BUFFER, (long) start * WORDS * 4, staging);
            staging.clear();
            start = dirty.nextSetBit(end);
        }
        dirty.clear();
        // Reuse the command binding only for this independent compute pass.
        GpuBindings.bindBase(GL43.GL_SHADER_STORAGE_BUFFER, ParticleBuffers.EMIT_BB, buffer);
        GpuBindings.bind(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    public void clear() {
        occupied.clear();
        dirty.clear();
        highWater = 0;
        nextFree = 0;
        maxRate = 0;
    }

    public void free() {
        storage.close();
        buffer = 0;
        clear();
        staging = BufferUtils.createFloatBuffer(0);
    }
}
