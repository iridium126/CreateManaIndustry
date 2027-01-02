package com.iridium126.createmanaindustry.content.allaystorm;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.BitSet;
import net.minecraft.core.BlockPos;

/** Live clearance index. Optional columns can absorb a blast but never gate lift. */
class ExcavationVolume {
    static final class Column {
        final int x, z;
        int floor = Integer.MAX_VALUE, roof = Integer.MIN_VALUE;
        final BitSet rock = new BitSet();
        boolean optional, excavated;
        int exit = Integer.MAX_VALUE;
        int clearBottom() { return Math.max(roof + 1, floor + rock.length()); }
        Column(long key) { x = BlockPos.getX(key); z = BlockPos.getZ(key); }
        boolean projected() { return roof != Integer.MIN_VALUE; }
        BlockPos top() { return new BlockPos(x, floor + rock.length() - 1, z); }
    }

    final Long2ObjectOpenHashMap<Column> columns = new Long2ObjectOpenHashMap<>();
    final LongOpenHashSet cargo = new LongOpenHashSet();

    private int remaining;
    java.util.function.Consumer<Column> onHeightChange;

    final Column column(int x, int z) {
        return columns.computeIfAbsent(BlockPos.asLong(x, 0, z), Column::new);
    }

    Column at(BlockPos p) { return columns.get(BlockPos.asLong(p.getX(), 0, p.getZ())); }

    boolean swept(BlockPos p) {
        var c = at(p);
        return c != null && p.getY() >= c.floor && !cargo.contains(p.asLong());
    }

    boolean rock(BlockPos p) {
        var c = at(p);
        return c != null && p.getY() >= c.floor && c.rock.get(p.getY() - c.floor);
    }

    void set(BlockPos p, boolean solid) {
        var c = at(p);
        if (c == null || p.getY() < c.floor || cargo.contains(p.asLong())) return;
        int bit = p.getY() - c.floor;
        if (c.rock.get(bit) == solid) return;
        int previous = c.rock.length();
        c.rock.set(bit, solid);
        if (!solid) c.excavated = true;
        if (onHeightChange != null && (previous != c.rock.length() || c.optional)) onHeightChange.accept(c);
        if (!c.optional) remaining += solid ? 1 : -1;
    }

    int remaining() { return remaining; }

}
