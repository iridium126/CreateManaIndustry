package com.iridium126.createmanaindustry.content.allaystorm.network;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.BitSet;
import java.util.Random;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormRanksTest {
    private int roundTrip(BitSet bits, int mode) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            long[] words = bits.toLongArray();
            StormRanks.write(buf, words);
            int size = buf.readableBytes();
            if (mode >= 0) assertEquals(mode, buf.getUnsignedByte(0));
            assertTrue(size <= 3 + 8*words.length);
            assertArrayEquals(words, StormRanks.read(buf));
            assertFalse(buf.isReadable());
            return size;
        } finally { buf.release(); }
    }

    @Test void exactSizesAndRoundTripAllModes() {
        var bits = new BitSet();
        assertEquals(2, roundTrip(bits, 0));
        bits.set(12287);
        assertEquals(4, roundTrip(bits, 1));
        bits.set(0,12288);
        assertEquals(5, roundTrip(bits, 2));
        bits.clear();
        for (int i=12224; i<12288; i+=2) bits.set(i);
        assertEquals(11, roundTrip(bits, 3));
        for (int i=0; i<12224; i+=2) bits.set(i);
        assertEquals(1539, roundTrip(bits, 0));
        Random random = new Random(8724);
        for (int n = 1; n <= 8192; n *= 2) {
            bits.clear();
            for (int k=0;k<n;k++) bits.set(random.nextInt(12288));
            roundTrip(bits, -1);
        }
    }

    @Test void geodeSeatWordsAbove255UseWideIndexes() {
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var seats = new long[512];
            seats[511] = 0x5555555555555555L;
            StormRanks.writeSeats(b, seats);
            assertEquals(12, b.readableBytes());
            assertArrayEquals(seats, StormRanks.readSeats(b));
            b.clear();
            b.writeByte(3).writeVarInt(1).writeShort(512).writeLong(1);
            assertThrows(DecoderException.class, () -> StormRanks.readSeats(b));
        } finally { b.release(); }
    }

    @Test void rejectsInvalidRangesAndDuplicateWords() {
        var b = new FriendlyByteBuf(Unpooled.buffer());
        try {
            b.writeByte(2).writeVarInt(1).writeVarInt(12287).writeVarInt(2);
            assertThrows(DecoderException.class, () -> StormRanks.read(b));
            b.clear();
            b.writeByte(1).writeVarInt(1).writeVarInt(Integer.MAX_VALUE);
            assertThrows(DecoderException.class, () -> StormRanks.read(b));
            b.clear();
            b.writeByte(3).writeVarInt(2).writeByte(2).writeLong(1).writeByte(2).writeLong(1);
            assertThrows(DecoderException.class, () -> StormRanks.read(b));
        } finally { b.release(); }
    }
}
