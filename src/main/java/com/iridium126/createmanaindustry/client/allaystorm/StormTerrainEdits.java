package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormBlastPacket;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiPredicate;
import org.lwjgl.opengl.*;
import org.lwjgl.system.MemoryUtil;
import static com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.*;

/** Sparse cell overrides between a world change and publication of its replacement terrain page. */
public final class StormTerrainEdits implements AutoCloseable {
    private static final int TEXTURE_UNIT = 6;
    public record Snapshot(long revision, int[] words) {
        public int bytes() { return words.length * Integer.BYTES; }
        public void write(ByteBuffer out) { for (int word : words) out.putInt(word); }
    }
    public static final Snapshot EMPTY = new Snapshot(0, new int[4]);
    // The edit index stores a 128-word page offset and two flags. Clear-only rows keep the original layout.
    private static final int SOLID_ONLY = 1 << 29, BOTH = 1 << 30;

    private static final class Mask {
        int[] clear, solid;

        boolean set(int cell, boolean occupied) {
            int word = cell >>> 5, bit = 1 << (cell & 31);
            int[] selected = occupied ? solid : clear;
            if (selected != null && (selected[word] & bit) != 0) return false;
            if (selected == null) {
                selected = new int[WORDS];
                if (occupied) solid = selected;
                else clear = selected;
            }
            selected[word] |= bit;
            var opposite = occupied ? clear : solid;
            if (opposite != null) opposite[word] &= ~bit;
            return true;
        }

        boolean clears(int cell) { return clear != null && (clear[cell >>> 5] & (1 << (cell & 31))) != 0; }
        boolean fills(int cell) { return solid != null && (solid[cell >>> 5] & (1 << (cell & 31))) != 0; }
    }

    private final Map<Section, Mask> masks = new LinkedHashMap<>();
    private long received, revision;
    private StormIdentity stream;
    private Snapshot snapshot = EMPTY, uploadedSnapshot = EMPTY;
    private int texture, buffer, capacity;
    private ByteBuffer staging;

    void accept(ClientboundStormBlastPacket packet, StormCollisionCache cache) {
        if (!packet.identity().equals(stream)) {
            stream = packet.identity();
            received = 0;
        }
        if (packet.revision() <= received) return;
        received = packet.revision();
        for (var group : packet.groups()) {
            var section = new Section(group.x(), group.y(), group.z());
            if (!cache.requested(section)) continue;
            var mask = masks.computeIfAbsent(section, unused -> new Mask());
            boolean changed = false;
            for (short cell : group.cells()) changed |= mask.set(cell, false);
            if (changed) revision++;
        }
    }

    private void set(Section key, int cell, boolean solid) {
        if (masks.computeIfAbsent(key, unused -> new Mask()).set(cell, solid)) revision++;
    }

    boolean observe(Section key, int cell, boolean solid, boolean baseSolid, boolean written) {
        var mask = masks.get(key);
        boolean pendingClear = mask != null && mask.clears(cell);
        boolean pendingFill = mask != null && mask.fills(cell);
        // A neighbour notification may still see the old client block after the server's clear.
        if (pendingClear && solid && baseSolid && !written) return false;
        boolean reversed = solid ? pendingClear : pendingFill;
        if (solid != baseSolid || reversed) set(key, cell, solid);
        return solid != baseSolid || reversed;
    }

    void forget(Section section) {
        if (masks.remove(section) != null) revision++;
    }

    void forgetColumn(int x, int z) {
        if (masks.keySet().removeIf(section -> section.x() == x && section.z() == z)) revision++;
    }

    void retire(StormCollisionCache cache, BiPredicate<Section, Page> published) {
        for (var it = masks.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            var section = entry.getKey();
            if (!cache.requested(section)) {
                it.remove();
                revision++;
                continue;
            }
            var page = cache.fresh(section);
            if (page == null || !published.test(section, page)) continue;
            var mask = entry.getValue();
            boolean changed = false;
            for (int word = 0; word < WORDS; word++) {
                if (mask.clear != null) {
                    int retained = mask.clear[word] & page.word(word);
                    changed |= retained != mask.clear[word];
                    mask.clear[word] = retained;
                }
                if (mask.solid != null) {
                    int retained = mask.solid[word] & ~page.word(word);
                    changed |= retained != mask.solid[word];
                    mask.solid[word] = retained;
                }
            }
            if (empty(mask.clear)) mask.clear = null;
            if (empty(mask.solid)) mask.solid = null;
            if (mask.clear == null && mask.solid == null) it.remove();
            if (changed) revision++;
        }
    }

    private static boolean empty(int[] words) {
        if (words != null) for (int word : words) if (word != 0) return false;
        return true;
    }

    private ParticleSpace nativeSpace;
    private Snapshot nativeSnapshot;
    public Snapshot nativeSnapshot() {
        var origin=ParticleSpace.storm();
        if (origin.equals(ParticleSpace.ZERO)) return snapshot();
        if (origin.equals(nativeSpace) && nativeSnapshot.revision == revision) return nativeSnapshot;
        var local=new LinkedHashMap<Section,Mask>();
        masks.forEach((s,m)->local.put(new Section(s.x()-(origin.x()>>4),
                s.y()-(origin.y()>>4),s.z()-(origin.z()>>4)),m));
        nativeSnapshot=packMasks(revision,local);
        nativeSpace=origin;
        return nativeSnapshot;
    }

    public Snapshot snapshot() {
        if (snapshot.revision == revision) return snapshot;
        return snapshot = packMasks(revision, masks);
    }

    public static Snapshot pack(long revision, Map<Section, int[]> clears) {
        var edits = new LinkedHashMap<Section, Mask>();
        clears.forEach((key, words) -> {
            var mask = new Mask();
            mask.clear = words;
            edits.put(key, mask);
        });
        return packMasks(revision, edits);
    }

    private static Snapshot packMasks(long revision, Map<Section, Mask> masks) {
        var sections = new LinkedHashMap<Section, Integer>();
        int pages = 0;
        for (var entry : masks.entrySet()) {
            var mask = entry.getValue();
            boolean clear = !empty(mask.clear), solid = !empty(mask.solid);
            if (!clear && !solid) continue;
            sections.put(entry.getKey(), pages | (solid ? (clear ? BOTH : SOLID_ONLY) : 0));
            pages += clear && solid ? 2 : 1;
        }
        if (pages == 0) return new Snapshot(revision, new int[]{0, 0, 0, (int) revision});
        var index = table(sections);
        int base = 4 + index.words().length;
        var words = new int[base + pages * WORDS];
        words[0] = index.primaryRows();
        words[1] = index.overflow();
        words[2] = pages;
        words[3] = (int) revision;
        System.arraycopy(index.words(), 0, words, 4, index.words().length);
        sections.forEach((key, slot) -> {
            var mask = masks.get(key);
            int at = base + (slot & ~(SOLID_ONLY | BOTH)) * WORDS;
            var first = (slot & SOLID_ONLY) != 0 ? mask.solid : mask.clear;
            System.arraycopy(first, 0, words, at, WORDS);
            if ((slot & BOTH) != 0) System.arraycopy(mask.solid, 0, words, at + WORDS, WORDS);
        });
        return new Snapshot(revision, words);
    }

    void prepare() {
        var source = snapshot();
        if (source.words()[0] == 0 || uploadedSnapshot == source) return;
        if (buffer == 0) {
            buffer = GL45.glCreateBuffers();
            texture = GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
        }
        var previous = uploadedSnapshot.words();
        if (capacity < source.bytes()) {
            capacity = Math.max(4096, Integer.highestOneBit(source.bytes() - 1) << 1);
            GL45.glNamedBufferData(buffer, capacity, GL15.GL_DYNAMIC_COPY);
            GL45.glTextureBuffer(texture, GL30.GL_R32UI, buffer);
            previous = new int[0];
        }
        int[] words = source.words();
        if (staging == null) staging = MemoryUtil.memAlloc(capacity).order(ByteOrder.nativeOrder());
        else if (staging.capacity() < capacity) staging = MemoryUtil.memRealloc(staging, capacity).order(ByteOrder.nativeOrder());
        // Merge nearby writes and bound the number of driver calls for widely scattered edits.
        int first = 0, ranges = 0;
        while (first < words.length) {
            if (first < previous.length && words[first] == previous[first]) {
                first++;
                continue;
            }
            int end = first + 1;
            if (++ranges == 32 || first >= previous.length) end = words.length;
            else for (int i = end; i < words.length && i <= end + 16; i++) {
                if (i >= previous.length || words[i] != previous[i]) end = i + 1;
            }
            staging.clear();
            for (int i = first; i < end; i++) staging.putInt(words[i]);
            GpuReplayCommands.namedBufferSubData(buffer, (long) first * Integer.BYTES, staging.flip());
            first = end;
        }
        uploadedSnapshot = source;
    }

    long publishedRevision() {
        return texture != 0 && uploadedSnapshot.revision() == revision ? revision : -1;
    }

    public void bind(int program,long baseRevision) {
        boolean enabled = texture != 0 && uploadedSnapshot.revision() == revision && uploadedSnapshot.words()[0] != 0;
        GpuUniforms.setIntUniform(program, "uStormTerrainEdited", enabled ? 1 : 0);
        GpuUniforms.uniform1ui(program, GpuUniforms.loc(program,"uStormCollisionRevision"),
                (int) baseRevision ^ (int) revision * 0x9e3779b9);
        if (enabled) GpuBindings.texture(TEXTURE_UNIT, GL31.GL_TEXTURE_BUFFER, texture);
    }

    @Override public void close() {
        GpuObjectNames.deleteTexture(texture);
        GpuBufferNames.delete(buffer);
        buffer = texture = capacity = 0;
        uploadedSnapshot = EMPTY;
        if (staging != null) MemoryUtil.memFree(staging);
        staging = null;
        masks.clear();
    }
}
