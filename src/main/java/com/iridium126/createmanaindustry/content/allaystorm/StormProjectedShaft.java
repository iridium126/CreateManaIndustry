package com.iridium126.createmanaindustry.content.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormShaftPackets.*;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.BitSet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.Vec3;

/** Independent of the drill, the cargo and the current crew. Coordinates stay in the original world. */
final class StormProjectedShaft {
    final int x, z, width, depth, bottom;
    int mouth;
    private final int[] cells;
    private int[] empty;
    private final BitSet dirty = new BitSet();
    private boolean urgent;

    StormProjectedShaft(TrialChamberGeometry geometry, int mouth) {
        int lx = Integer.MAX_VALUE, lz = lx, hx = Integer.MIN_VALUE, hz = hx;
        for (var c : geometry.survey) {
            lx = Math.min(lx, c.x); lz = Math.min(lz, c.z);
            hx = Math.max(hx, c.x); hz = Math.max(hz, c.z);
        }
        x = lx; z = lz; width = hx-lx+1; depth = hz-lz+1;
        bottom = geometry.bottom - 1;
        this.mouth = mouth;
        if ((long)width * depth > MAX_CELLS) throw new IllegalArgumentException("Shaft too large");
        cells = new int[width * depth];
        empty = new int[cells.length];
        for (var c : geometry.survey) changed(c);
        geometry.onHeightChange = this::changed;
    }

    Vec3 center(int y) { return new Vec3(x + width*.5, y, z + depth*.5); }
    float radius() { return (float)(Math.hypot(width, depth)*.5); }

    void changed(ExcavationVolume.Column c) {
        if (c.optional && !c.excavated) return;
        int i = (c.z-z)*width + c.x-x;
        int height = BIAS + c.clearBottom();
        int word = height | (c.exit == Integer.MAX_VALUE ? 0 : (BIAS + c.exit) << 16);
        empty[i] = BIAS + c.floor + c.rock.length();
        if (word == cells[i]) return;
        urgent |= height > (cells[i] & 65535);
        cells[i] = word;
        dirty.set(i);
    }

    void departed() {
        if (empty == null) return;
        for (int i = 0; i < cells.length; i++) if (cells[i] != empty[i]) {
            cells[i] = empty[i];
            dirty.set(i);
        }
        empty = null;
        urgent = true;
    }

    boolean pending(long tick) { return urgent || (!dirty.isEmpty() && tick % 4 == 0); }
    void published() { dirty.clear(); urgent = false; }

    Grid patch(boolean snapshot) {
        if (snapshot) return new Grid(x,z,width,depth,true,new int[]{0,cells.length},cells.clone());
        var runs = new IntArrayList();
        var values = new IntArrayList(dirty.cardinality());
        for (int i = dirty.nextSetBit(0); i >= 0;) {
            int end = dirty.nextClearBit(i);
            runs.add(i); runs.add(end-i);
            values.addElements(values.size(), cells, i, end-i);
            i = dirty.nextSetBit(end);
        }
        return new Grid(x,z,width,depth,false,runs.toIntArray(),values.toIntArray());
    }

    void save(CompoundTag tag) {
        tag.putIntArray("Bounds", new int[]{x,z,width,depth,bottom,mouth});
        tag.putIntArray("Clear", cells.clone());
        if (empty != null) tag.putIntArray("Departed", empty.clone());
    }

    private StormProjectedShaft(int[] b, int[] clear, int[] departed) {
        x=b[0]; z=b[1]; width=b[2]; depth=b[3]; bottom=b[4]; mouth=b[5];
        cells=clear.clone();
        if (departed.length == clear.length) empty=departed.clone();
    }

    static StormProjectedShaft load(CompoundTag tag) {
        int[] b=tag.getIntArray("Bounds"), clear=tag.getIntArray("Clear");
        if (b.length!=6 || b[2]<=0 || b[3]<=0 || (long)b[2]*b[3]!=clear.length || clear.length>MAX_CELLS) return null;
        return new StormProjectedShaft(b, clear, tag.getIntArray("Departed"));
    }
}
