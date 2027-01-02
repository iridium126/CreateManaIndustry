package com.iridium126.createmanaindustry.client.allaystorm;

import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;
import com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.Frame;
import com.iridium126.createmanaindustry.content.allaystorm.StormShaftPackets.Grid;
import java.util.*;

/** Compact, stable while the visible set is unchanged. GL and native consumers
 * advance independently. Native patches own their bytes until the journal retires. */
public final class StormShaftAtlas {
    static final class Page {
        final int[] data;
        final BitSet gl = new BitSet(), gpu = new BitSet();
        int offset;
        Page(int size) { data = new int[size]; }
    }
    private final TreeMap<Integer,Page> pages = new TreeMap<>();
    private int words;
    public int words() { return words; }

    void clear() { pages.clear(); words = 0; }

    boolean accept(int id, Grid grid) {
        Page page = pages.get(id);
        if (grid == null) {
            if (pages.remove(id) != null) compact();
            return true;
        }
        int size = grid.width() * grid.depth();
        if (grid.snapshot()) {
            if (words + size - (page == null ? 0 : page.data.length) > STORM_SHAFT_WORDS) return false;
            pages.put(id, page = new Page(size));
            compact();
        } else if (page == null || page.data.length != size) return false;
        grid.apply(page.data, page.gl);
        for (int i = 0; i < grid.runs().length; i+=2)
            page.gpu.set(grid.runs()[i], grid.runs()[i] + grid.runs()[i+1]);
        return true;
    }

    private void compact() {
        words = 0;
        for (var p : pages.values()) {
            p.offset = words;
            words += p.data.length;
            p.gl.set(0,p.data.length);
            p.gpu.set(0,p.data.length);
        }
    }

    public int address(Frame frame) { return pages.get(frame.id()).offset + 1; }

    public void invalidateNative() {
        for (var page : pages.values()) page.gpu.set(0,page.data.length);
    }

    private void drain(boolean gl, int base, java.util.function.Consumer<StormMovingTerrain.Patch> sink) {
        for (var page : pages.values()) {
            var bits = gl ? page.gl : page.gpu;
            for (int i = bits.nextSetBit(0); i >= 0;) {
                int end = bits.nextClearBit(i), next = bits.nextSetBit(end);
                while (next >= 0 && next - end <= 32) {
                    end = bits.nextClearBit(next);
                    next = bits.nextSetBit(end);
                }
                sink.accept(new StormMovingTerrain.Patch(base + page.offset + i,
                        gl ? page.data : Arrays.copyOfRange(page.data,i,end), gl ? i : 0, end-i));
                i = next;
            }
            bits.clear();
        }
    }

    void upload(int buffer, int base, boolean recreate) {
        if (recreate) for (var p : pages.values()) p.gl.set(0,p.data.length);
        drain(true,base,patch -> patch.upload(buffer));
    }

    public StormMovingTerrain.Upload append(StormMovingTerrain.Upload terrain) {
        if (pages.isEmpty()) return terrain;
        var patches = new ArrayList<>(terrain.patches());
        drain(false,STORM_MOVING_WORDS,patches::add);
        return patches.size() == terrain.patches().size() ? terrain : new StormMovingTerrain.Upload(List.copyOf(patches));
    }
}
