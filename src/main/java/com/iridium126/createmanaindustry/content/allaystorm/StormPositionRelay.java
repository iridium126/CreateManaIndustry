package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormPositionsPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormPositionsPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormPositionFrame;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.BitSet;

/** Bounded visual history per dimension. Gameplay never consumes these samples. */
final class StormPositionRelay {
    private static final int STRIDE = ServerboundStormPositionsPacket.STRIDE;
    private static final int NEAR = 32, FAR = 96, MID_PERIOD = 10;
    private record Batch(ClientboundStormPositionsPacket packet, BitSet removed) {}
    private final java.util.ArrayDeque<Batch> history = new java.util.ArrayDeque<>();
    private ClientboundStormPositionsPacket latest;
    private final BitSet invalid = new BitSet();

    static final class Observer {
        private long lastMid = Long.MIN_VALUE;
        void reset() { lastMid = Long.MIN_VALUE; }
    }

    void clear() {
        history.clear();
        latest = null;
        invalid.clear();
    }

    void invalidate(int member) {
        if (latest != null) invalid.set(member);
        for (var batch : history) batch.removed.set(member);
    }

    void publish(ServerboundStormPositionsPacket packet) {
        invalid.clear();
        latest = new ClientboundStormPositionsPacket(packet.dimension(), packet.epoch(), packet.gameTime(),
                packet.frame(), packet.entries());
        history.addFirst(new Batch(latest, new BitSet()));
        while (history.size() > 16 || packet.gameTime() - history.getLast().packet.gameTime() > 16)
            history.removeLast();
    }

    /** Preserve sample clocks and origins. A new generation may consume the old source only
     * as a one-time, low-confidence seed on the successor itself, never for onward relay. */
    java.util.List<ClientboundStormPositionsPacket> recover(StormIdentity id, long source, long destination,
            Vec3 eye, BitSet reserved, BitSet dead, long now) {
        var frames = new java.util.ArrayList<ClientboundStormPositionsPacket>();
        var seen = new BitSet();
        int remaining = 512;
        for (var batch : history) {
            var packet = batch.packet;
            var origin = packet.frame();
            long age = now - packet.gameTime();
            if (age < 0 || age > 12 || origin.generation() != source || !id.equals(packet.identity())) continue;
            float[] rows = packet.entries();
            float[] selected = new float[Math.min(rows.length, remaining * STRIDE)];
            int count = 0;
            for (int i = 0; i < rows.length && count < selected.length; i += STRIDE) {
                int member = (int)rows[i];
                if (seen.get(member)) continue;
                seen.set(member);
                if (batch.removed.get(member) || dead.get(member) || reserved.get(member)) continue;
                if (eye.distanceToSqr((double)origin.x()+rows[i+2], (double)origin.y()+rows[i+3], (double)origin.z()+rows[i+4]) > NEAR*NEAR)
                    continue;
                System.arraycopy(rows, i, selected, count, STRIDE);
                count += STRIDE;
            }
            if (count == 0) continue;
            remaining -= count / STRIDE;
            frames.addFirst(new ClientboundStormPositionsPacket(id.dimension(), id.epoch(), packet.gameTime(),
                    new StormPositionFrame(destination, origin.x(), origin.y(), origin.z()), Arrays.copyOf(selected, count)));
            if (remaining == 0 || frames.size() == 3) break;
        }
        return frames;
    }

    ClientboundStormPositionsPacket seed(StormInteractionSamples.VisualSeed seed, StormIdentity id,
                                        StormPositionFrame origin, BitSet dead) {
        if (seed == null) return null;
        int count = Math.min(ServerboundStormPositionsPacket.MAX_ENTRIES, seed.samples().size());
        float[] rows = new float[count * STRIDE];
        int offset = 0;
        for (var sample : seed.samples()) {
            if (invalid.get(sample.member()) || dead.get(sample.member())) continue;
            if (origin.append(rows, offset, sample)) offset += STRIDE;
            if (offset == rows.length) break;
        }
        return offset == 0 ? null : new ClientboundStormPositionsPacket(id.dimension(), id.epoch(), seed.tick(),
                origin, offset == rows.length ? rows : Arrays.copyOf(rows, offset));
    }

    ClientboundStormPositionsPacket select(Observer observer, Vec3 eye, BitSet reserved, BitSet dead,
                                          StormIdentity id, long generation, long now, boolean joining) {
        var packet = latest;
        if (packet == null || !packet.identity().equals(id) || packet.frame().generation() != generation
                || joining && now - packet.gameTime() > StormInteractionSamples.MAX_AGE) return null;
        boolean allowMid = observer.lastMid == Long.MIN_VALUE || packet.gameTime() - observer.lastMid >= MID_PERIOD;
        var origin = packet.frame();
        float[] rows = packet.entries();
        float[] selected = null;
        int size = 0;
        for (int i = 0; i < rows.length; i += STRIDE) {
            int member = (int) rows[i];
            if (invalid.get(member) || dead.get(member)) continue;
            if (!reserved.get(member)) {
                double distance = eye.distanceToSqr((double)origin.x() + rows[i + 2], (double)origin.y() + rows[i + 3], (double)origin.z() + rows[i + 4]);
                if (distance > FAR * FAR) continue;
                if (distance > NEAR * NEAR) {
                    if (!allowMid) continue;
                    observer.lastMid = packet.gameTime();
                }
            }
            if (size != i && selected == null) selected = Arrays.copyOf(rows, rows.length);
            if (selected != null) System.arraycopy(rows, i, selected, size, STRIDE);
            size += STRIDE;
        }
        if (size == 0) return null;
        if (size == rows.length) return packet;
        return new ClientboundStormPositionsPacket(packet.dimension(), packet.epoch(), packet.gameTime(), origin,
                Arrays.copyOf(selected == null ? rows : selected, size));
    }
}
