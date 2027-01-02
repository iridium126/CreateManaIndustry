package com.iridium126.createmanaindustry.content.allaystorm;

import io.netty.handler.codec.DecoderException;
import java.util.BitSet;
import net.minecraft.network.RegistryFriendlyByteBuf;

/** Sparse column patches. Zero is outside the shaft. Low 16 bits encode the first
 * clear block, high 16 bits the lowest exposed side exit under a lip. */
public final class StormShaftPackets {
    private StormShaftPackets() {}
    public static final int BIAS = 8192;
    public static final int MAX_CELLS = 131072;

    public record Grid(int x, int z, int width, int depth, boolean snapshot, int[] runs, int[] values) {
        public void apply(int[] target, BitSet dirty) {
            int from = 0;
            for (int i = 0; i < runs.length; i += 2) {
                int start = runs[i], length = runs[i+1];
                System.arraycopy(values, from, target, start, length);
                dirty.set(start, start + length);
                from += length;
            }
        }

        void write(RegistryFriendlyByteBuf out) {
            out.writeInt(x).writeInt(z);
            out.writeVarInt(width).writeVarInt(depth);
            out.writeBoolean(snapshot);
            out.writeVarInt(runs.length / 2);
            int end = 0, from = 0;
            for (int i = 0; i < runs.length; i += 2) {
                int start = runs[i], length = runs[i+1];
                out.writeVarInt(start - end).writeVarInt(length);
                end = start + length;
                for (int j = 0; j < length; j++) out.writeInt(values[from++]);
            }
        }

        static Grid read(RegistryFriendlyByteBuf in) {
            int x = in.readInt(), z = in.readInt(), width = in.readVarInt(), depth = in.readVarInt();
            boolean snapshot = in.readBoolean();
            int count = in.readVarInt();
            if (width <= 0 || depth <= 0 || (long) width * depth > MAX_CELLS
                    || count < 0 || count > width * depth || Math.abs((long)x) > 32000000 || Math.abs((long)z) > 32000000)
                throw new DecoderException("Invalid shaft grid");
            int[] runs = new int[count * 2];
            var values = new it.unimi.dsi.fastutil.ints.IntArrayList();
            int end = 0;
            for (int i = 0; i < runs.length; i += 2) {
                int gap = in.readVarInt(), length = in.readVarInt();
                if (gap < 0 || length <= 0 || (long)end + gap + length > width * depth)
                    throw new DecoderException("Invalid shaft patch");
                runs[i] = end + gap;
                runs[i+1] = length;
                end += gap + length;
                for (int j = 0; j < length; j++) values.add(in.readInt());
            }
            return new Grid(x, z, width, depth, snapshot, runs, values.toIntArray());
        }
    }
}
