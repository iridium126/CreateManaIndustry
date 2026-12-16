package com.iridium126.createmanaindustry.content.allaystorm.network;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Process-local codec counts, before transport framing and compression. */
public final class StormTraffic {
    private static final ConcurrentSkipListMap<String, Counter> COUNTERS = new ConcurrentSkipListMap<>();
    private static volatile long since = System.nanoTime();

    private StormTraffic() {}

    private static final class Counter {
        final LongAdder packets = new LongAdder();
        final LongAdder bytes = new LongAdder();

        void add(int size) {
            packets.increment();
            bytes.add(size);
        }
    }

    public static <T extends CustomPacketPayload> StreamCodec<RegistryFriendlyByteBuf, T> measure(
            StreamCodec<RegistryFriendlyByteBuf, T> codec) {
        return StreamCodec.of((buffer, packet) -> {
            int start = buffer.writerIndex();
            codec.encode(buffer, packet);
            count("out ", packet, buffer.writerIndex() - start);
        }, buffer -> {
            int start = buffer.readerIndex();
            T packet = codec.decode(buffer);
            count("in ", packet, buffer.readerIndex() - start);
            return packet;
        });
    }

    private static void count(String direction, CustomPacketPayload packet, int bytes) {
        COUNTERS.computeIfAbsent(direction + packet.type().id().getPath(), key -> new Counter()).add(bytes);
    }

    public static List<String> report(boolean reset) {
        var lines = new ArrayList<String>();
        lines.add("Process payloads before compression over " + (System.nanoTime() - since) / 1_000_000 + " ms");
        COUNTERS.forEach((key, counter) -> lines.add(key + "  " + counter.packets.sum() + " packets  "
                + counter.bytes.sum() + " B"));
        if (reset) {
            COUNTERS.clear();
            since = System.nanoTime();
            lines.add("Counters reset");
        }
        return lines;
    }
}
