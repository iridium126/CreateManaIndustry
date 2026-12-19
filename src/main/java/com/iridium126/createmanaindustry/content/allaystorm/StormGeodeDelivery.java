package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.ArrayDeque;
import java.util.function.Consumer;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Frame;
import static com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.*;

/** One active observer. Keep the in-flight revision contiguous and its dependent deltas ordered. */
final class StormGeodeDelivery {
    static final int BUDGET = 32 * 1024;
    private final ArrayDeque<Frame> parts = new ArrayDeque<>();
    private StormIdentity identity;

    void clear() {
        parts.clear();
        identity = null;
    }

    boolean pending() { return !parts.isEmpty(); }

    boolean backlogged(int id) {
        if (parts.size() < 96) return false;
        int queued = 0;
        for (var part : parts) if (part.id() == id && part.delta() && ++queued >= 96) return true;
        return false;
    }

    void offer(Frame frame, Consumer<Frame> send) {
        if (!frame.identity().equals(identity)) {
            clear();
            identity = frame.identity();
        }
        if (frame.phase() >= END) {
            if (frame.phase() <= IMPACT) parts.removeIf(p -> p.id() == frame.id());
            send.accept(frame);
            return;
        }
        if (!frame.delta()) {
            // A new phase supersedes any partial predecessor. Finish an already-started
            // snapshot of the same phase so frequent roster refreshes cannot starve it.
            Frame head = parts.peekFirst();
            boolean started = head != null && head.part() > 0 && head.id() == frame.id()
                    && head.phase() == frame.phase() && !head.delta();
            parts.removeIf(p -> p.id() == frame.id() && (!started || p.revision() != head.revision()));
            if (started && head.revision() == frame.revision()) return;
        }
        frame.send(parts::addLast);
    }

    static int byteBound(Frame frame) {
        // ResourceLocation characters are ASCII. Fixed fields + worst-case VarInts and raw routes.
        int bytes = 144 + frame.identity().dimension().toString().length();
        for (var seat : frame.seats()) bytes += 18 + 4 * seat.route().size() + (seat.entry()==null ? 0 : 14);
        return bytes;
    }

    void drain(StormIdentity current, Consumer<Frame> send) {
        if (!current.equals(identity)) {
            clear();
            return;
        }
        int remaining = BUDGET;
        while (!parts.isEmpty()) {
            int size = byteBound(parts.getFirst());
            if (size > remaining && remaining != BUDGET) break;
            remaining -= size;
            send.accept(parts.removeFirst());
        }
    }
}
