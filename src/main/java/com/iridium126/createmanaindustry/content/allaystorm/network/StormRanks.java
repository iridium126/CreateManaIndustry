package com.iridium126.createmanaindustry.content.allaystorm.network;

import io.netty.handler.codec.DecoderException;
import java.util.BitSet;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.VarInt;

/** A self-contained set of attack ranks. Packet semantics decide whether it is a snapshot or an addition. */
public final class StormRanks {
    private static final int WORDS = 192;
    private static final int SEAT_WORDS =
            com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.MAX_SEATS / Long.SIZE;
    private static final int FULL = 0, GAPS = 1, RUNS = 2, INDEXED = 3;
    private StormRanks() {}

    static void write(FriendlyByteBuf out, long[] words) {
        write(out, words, WORDS);
    }

    public static void writeSeats(FriendlyByteBuf out, long[] words) {
        write(out, words, SEAT_WORDS);
    }

    private static void write(FriendlyByteBuf out, long[] words, int maxWords) {
        if (words.length > maxWords || words.length == 0 || words[words.length-1] == 0) {
            out.writeByte(FULL).writeLongArray(words);
            return;
        }
        BitSet bits = BitSet.valueOf(words);
        int nonzero = 0, runs = 0, gapBytes = 0, runBytes = 0, cursor = 0;
        for (long word : words) if (word != 0) nonzero++;
        for (int first = bits.nextSetBit(0); first >= 0; first = bits.nextSetBit(cursor)) {
            int end = bits.nextClearBit(first);
            int gap = VarInt.getByteSize(first - cursor);
            runs++;
            gapBytes += gap + end - first - 1;
            runBytes += gap + VarInt.getByteSize(end - first);
            cursor = end;
        }
        gapBytes += VarInt.getByteSize(bits.cardinality());
        runBytes += VarInt.getByteSize(runs);
        int indexedBytes = (maxWords > 256 ? 10 : 9) * nonzero + VarInt.getByteSize(nonzero);
        int fullBytes = 8 * words.length + VarInt.getByteSize(words.length);
        if (fullBytes <= Math.min(indexedBytes, Math.min(gapBytes, runBytes))) {
            out.writeByte(FULL).writeLongArray(words);
        } else if (indexedBytes <= Math.min(gapBytes, runBytes)) {
            out.writeByte(INDEXED).writeVarInt(nonzero);
            for (int i = 0; i < words.length; i++) if (words[i] != 0) {
                if (maxWords > 256) out.writeShort(i);
                else out.writeByte(i);
                out.writeLong(words[i]);
            }
        } else {
            boolean ranges = runBytes < gapBytes;
            out.writeByte(ranges ? RUNS : GAPS).writeVarInt(ranges ? runs : bits.cardinality());
            cursor = 0;
            for (int first = bits.nextSetBit(0); first >= 0; first = bits.nextSetBit(cursor)) {
                out.writeVarInt(first - cursor);
                cursor = ranges ? bits.nextClearBit(first) : first+1;
                if (ranges) out.writeVarInt(cursor - first);
            }
        }
    }

    static long[] read(FriendlyByteBuf in) {
        return read(in, WORDS);
    }

    public static long[] readSeats(FriendlyByteBuf in) {
        return read(in, SEAT_WORDS);
    }

    private static long[] read(FriendlyByteBuf in, int maxWords) {
        int limit = maxWords * Long.SIZE;
        int mode = in.readUnsignedByte();
        if (mode == FULL) return in.readLongArray(new long[0], maxWords);
        int count = in.readVarInt();
        if (mode > INDEXED || count <= 0 || count > (mode == INDEXED ? maxWords : limit))
            throw new DecoderException("Invalid rank encoding");
        int cursor = 0;
        if (mode == INDEXED) {
            long[] words = new long[maxWords];
            for (int i = 0; i < count; i++) {
                int index = maxWords > 256 ? in.readUnsignedShort() : in.readUnsignedByte();
                if (index < cursor || index >= maxWords) throw new DecoderException("Invalid rank word");
                words[index] = in.readLong();
                cursor = index + 1;
            }
            return java.util.Arrays.copyOf(words, cursor);
        }
        BitSet bits = new BitSet();
        for (int i = 0; i < count; i++) {
            int gap = in.readVarInt(), length = mode == RUNS ? in.readVarInt() : 1;
            if (gap < 0 || gap >= limit - cursor || length <= 0 || length > limit - cursor - gap)
                throw new DecoderException("Invalid rank range");
            cursor += gap;
            bits.set(cursor, cursor + length);
            cursor += length;
        }
        return bits.toLongArray();
    }
}
