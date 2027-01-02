package com.iridium126.createmanaindustry.content.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.*;

import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** One roster for construction, lift and flight. Membership and pursuit slots
 * have independent lifetimes, including observer changes and paused bodies. */
abstract class StormCarryCrew {
    private static final long CHASE_TIMEOUT = 600;
    private final ChaseBudget chaseBudget;
    int id, phase, revision = 1;
    boolean rosterDirty;
    long gatherStarted;
    List<List<Integer>> routes;

    StormCarryCrew(int id, ChaseBudget budget) {
        this.id = id;
        chaseBudget = budget;
    }

    abstract void publishRoster(StormIdentity identity, Consumer<Frame> send);

    static final class ChaseBudget {
        private final SequencedSet<Object> waiting = new LinkedHashSet<>();
        private int occupied;

        int claim(Object site, int requested) {
            if (requested == 0) { waiting.remove(site); return 0; }
            waiting.add(site);
            int remaining = remaining();
            if (waiting.getFirst() != site || remaining <= 0) return 0;
            waiting.removeFirst();
            waiting.add(site);
            int count = Math.min(requested, Math.min(16, remaining));
            occupied += count;
            return count;
        }

        boolean deferIfFull(Object site) {
            if (remaining() > 0) return false;
            waiting.add(site);
            return true;
        }

        private int remaining() { return ServerConfig.stormGeodeMaxPursuers - occupied; }
        void release() { occupied--; }
        void leave(Object site) { waiting.remove(site); }
        int occupied() { return occupied; }
    }

    record CarrySeat(Vec3 local, int sector) {}
    static boolean crewReady(int ready, int seats) { return seats > 0 && ready * 10 >= seats * 9; }
    static CarrySeat seatAt(long cell) {
        Vec3 local = Vec3.atCenterOf(BlockPos.of(cell));
        int sector = Math.floorMod((int) Math.round(Math.atan2(local.z, local.x) * 4 / Math.PI), 8);
        return new CarrySeat(local, sector);
    }

    int[] members, generations, removedMembers;
    long[] chaseUntil;
    final BitSet occupied = new BitSet(), reachable = new BitSet(), chasing = new BitSet();
    final BitSet changedRanks = new BitSet();
    final ArrayDeque<Integer> vacancies = new ArrayDeque<>();
    UUID elected;
    boolean fullRoster;

    BitSet report = new BitSet();
    List<CarrySeat> seats;
    final void beginGather(long now) {
        members = new int[seats.size()];
        Arrays.fill(members, -1);
        generations = new int[seats.size()];
        removedMembers = new int[seats.size()];
        Arrays.fill(removedMembers, -1);
        chaseUntil = new long[seats.size()];
        occupied.clear();
        reachable.clear();
        changedRanks.clear();
        routes = null;
        phase = GATHER;
        gatherStarted = now;
        rosterDirty = true;
    }

    final void fillGather(AllayStormData storm, StormMemberRegistry reserved, long now) {
        if (now % 20 != 0 && !rosterDirty) return;
        int missing = 0;
        for (int rank = reachable.nextSetBit(0); rank >= 0; rank = reachable.nextSetBit(rank + 1))
            if (members[rank] < 0) missing++;
        if (missing == 0) return;
        var fresh = StormAttackMembers.selectExact(storm.count, storm.dead, reserved.mask(), missing, id ^ (int) now);
        int index = 0;
        for (int rank = reachable.nextSetBit(0); rank >= 0 && index < fresh.length;
             rank = reachable.nextSetBit(rank + 1)) {
            if (members[rank] < 0) assign(rank, fresh[index++], reserved);
        }
    }

    final void fillUnobserved(AllayStormData storm, StormMemberRegistry reserved) {
        if (occupied.cardinality() == members.length) return;
        closeChases();
        int missing = 0;
        for (int rank = 0; rank < members.length; rank++) {
            if (members[rank] < 0) missing++;
            else if (!occupied.get(rank)) {
                occupied.set(rank);
                changedRanks.set(rank);
                rosterDirty = true;
            }
        }
        if (missing == 0) return;
        int available = StormAttackMembers.available(storm.count, storm.dead, reserved.mask());
        if (available == 0 || phase == GATHER && available < missing) return;
        var fresh = StormAttackMembers.selectExact(storm.count, storm.dead, reserved.mask(), missing, id ^ storm.stormSeed);
        int index = 0;
        for (int rank = 0; rank < members.length && index < fresh.length; rank++) {
            if (members[rank] >= 0) continue;
            assign(rank, fresh[index++], reserved);
            occupied.set(rank);
        }
        vacancies.removeIf(rank -> members[rank] >= 0);
    }

    final void fillCarry(AllayStormData storm, StormMemberRegistry reserved,
                           long now, StormIdentity identity, Consumer<Frame> send) {
        if (chasing.isEmpty() && vacancies.isEmpty()) return;
        var confirmed = StormArrival.live(report, chasing, members, storm.dead);
        for (int rank = chasing.nextSetBit(0); rank >= 0; rank = chasing.nextSetBit(rank + 1)) {
            if (confirmed.get(rank)) {
                finishChase(rank);
                occupied.set(rank);
                changedRanks.set(rank);
                rosterDirty = true;
            } else if (now >= chaseUntil[rank]) {
                vacate(rank, reserved);
            }
        }
        publishRoster(identity, send);
        ChaseBudget budget = chaseBudget;
        if (vacancies.isEmpty()) { budget.leave(this); return; }
        if (budget.deferIfFull(this)) return;
        int available = StormAttackMembers.available(storm.count, storm.dead, reserved.mask());
        int count = budget.claim(this, Math.min(vacancies.size(), available));
        if (count == 0) return;
        int[] fresh = StormAttackMembers.selectExact(storm.count, storm.dead, reserved.mask(), count, id ^ (int) now);
        for (int member : fresh) {
            int rank = vacancies.removeFirst();
            assign(rank, member, reserved);
            chaseUntil[rank] = now + CHASE_TIMEOUT;
            chasing.set(rank);
        }
        for (int unused = fresh.length; unused < count; unused++) budget.release();
        if (vacancies.isEmpty()) budget.leave(this);
    }

    final void assign(int rank, int member, StormMemberRegistry reserved) {
        members[rank] = member;
        reserved.seat(id, member);
        generations[rank]++;
        changedRanks.set(rank);
        report.clear(rank);
        rosterDirty = true;
    }

    final void finishChase(int rank) {
        if (chasing.get(rank)) {
            chasing.clear(rank);
            chaseUntil[rank] = 0;
            chaseBudget.release();
        }
    }

    final void vacate(int rank, StormMemberRegistry reserved) {
        finishChase(rank);
        if (members[rank] >= 0) {
            reserved.release(id, members[rank]);
            removedMembers[rank] = members[rank];
            changedRanks.set(rank);
        }
        members[rank] = -1;
        occupied.clear(rank);
        report.clear(rank);
        if (phase == CARRY) vacancies.addLast(rank);
        rosterDirty = true;
    }

    final void closeChases() {
        if (!chasing.isEmpty()) {
            for (int rank = chasing.nextSetBit(0); rank >= 0; rank = chasing.nextSetBit(rank + 1))
                finishChase(rank);
        }
        chaseBudget.leave(this);
    }

}
