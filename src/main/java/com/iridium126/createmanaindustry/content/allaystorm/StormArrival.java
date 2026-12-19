package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.BitSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.world.phys.Vec3;

/** Epochs use the existing frame revision, also captured by asynchronous GPU readbacks. */
final class StormArrival {
    private StormArrival() {}

    static UUID nearest(Set<UUID> observers, Vec3 goal, Function<UUID, Vec3> position) {
        UUID best = null;
        double distance = Double.POSITIVE_INFINITY;
        for (UUID id : observers) {
            Vec3 point = position.apply(id);
            if (point == null) continue;
            double d = goal.distanceToSqr(point);
            if (d < distance || d == distance && (best == null || id.compareTo(best) < 0)) {
                best = id;
                distance = d;
            }
        }
        return best;
    }

    static BitSet live(BitSet reported, BitSet reachable, int[] members, BitSet dead) {
        var result = (BitSet) reported.clone();
        result.and(reachable);
        for (int i = result.nextSetBit(0); i >= 0; i = result.nextSetBit(i + 1))
            if (members[i] < 0 || dead.get(members[i])) result.clear(i);
        return result;
    }

    enum Role { CRANK, BURNER, STORAGE }
    enum Result { WAITING, ARRIVED, TIMEOUT, INVALID }

    /** The owner holds the reservation until completion/cancel, and excludes the
     * expired member when retrying. Recheck the endpoint incarnation at commit. */
    interface Work {
        boolean valid();
        default boolean attach(int member) { return false; }
        // Return a new reservation for the same operation or null if none is free.
        int replacement(int expiredMember);
        void finish(Result result, int member, Vec3 worldSeat, Vec3 worldPort);
    }

    static final class Dispatch {
        int member;
        final Role role;
        final Vec3 localPort, localSeat;
        final Work work;
        UUID elected;
        int generation, ticks;
        boolean seated, attached;
        Vec3 entry;
        StormGeodePackets.Entry transfer;

        Dispatch(int member, Role role, Vec3 port, Vec3 seat, Work work) {
            this.member = member;
            this.role = role;
            this.localPort = port;
            this.localSeat = seat;
            this.work = work;
        }

        // APPROACH during CARRY names a range target. CHASE always needs a rigid seat.
        Vec3 target() { return role == Role.STORAGE ? localPort : entry!=null && transfer==null && !attached ? entry : localSeat; }

        StormGeodePackets.Seat assignment(int rank, int state) {
            if (role == Role.STORAGE && state == StormGeodePackets.CHASE) state = StormGeodePackets.APPROACH;
            if (transfer!=null && state==StormGeodePackets.CHASE) state=StormGeodePackets.OCCUPIED;
            var motion = role==Role.CRANK && state==StormGeodePackets.OCCUPIED
                    ? transfer!=null ? transfer : new StormGeodePackets.Entry(localSeat,0) : null;
            return new StormGeodePackets.Seat(member,target(),0,rank,generation,state,java.util.List.of(),motion);
        }

        boolean hidden() { return attached && role == Role.BURNER; }


        boolean retry(int generation) {
            int next = work.replacement(member);
            if (next < 0 || next >= 131072 || next == member) return false;
            member = next;
            this.generation = generation;
            ticks = 0;
            transfer = null;
            seated = false;
            return true;
        }

        boolean elect(UUID observer) {
            if (java.util.Objects.equals(elected, observer)) return false;
            elected = observer;
            seated = false;
            return true;
        }

        void report(UUID sender, boolean arrived) {
            if (sender.equals(elected)) seated = arrived;
        }

        Result advance(boolean live, Vec3 seat, Vec3 port) {
            if (!live || !work.valid()) return Result.INVALID;
            if (elected == null) return Result.WAITING;
            if (seated && (role == Role.CRANK || role == Role.BURNER
                    ? seat.distanceToSqr(port) <= 1.0000001 : StormWarehouse.inReach(seat, port))) return Result.ARRIVED;
            return ++ticks >= 600 ? Result.TIMEOUT : Result.WAITING;
        }
    }
}
