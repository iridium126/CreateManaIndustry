package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormWavePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormWaveUpdate;
import io.netty.buffer.Unpooled;
import java.util.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;
import static com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.*;
import static org.junit.jupiter.api.Assertions.*;

class StormSpecialTrafficTest {
    private final StormIdentity id = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 7);

    private RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
    }

    private Frame create(int phase, int revision, List<Seat> seats) {
        return new Frame(id, 8, phase, null, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO,
                12, 3, 0, revision, false, seats);
    }

    @Test void maximumRosterStaysWithinBudgetWithCompactAndRawRoutes() {
        var delivery = new StormFormationDelivery();
        var seats = new ArrayList<Seat>();
        var sent = new ArrayList<Frame>();
        for (int i=0;i<MAX_SEATS;i++) {
            var route = Collections.nCopies(12, i%2==0 ? 1023 | 17<<10 | 900<<20 : 160);
            seats.add(new Seat(i+65536, Vec3.ZERO, 7, i, 2000000000, APPROACH, route));
        }
        delivery.offer(create(GATHER,1,seats),sent::add);
        assertTrue(sent.isEmpty());
        var b = buffer();
        int received = 0, index = 0;
        try {
            while (delivery.pending()) {
                delivery.drain(id,sent::add);
                assertFalse(sent.isEmpty());
                int bytes = 0;
                for (var frame : sent) {
                    assertEquals(index++, frame.part());
                    b.clear();
                    Frame.CODEC.encode(b,frame);
                    bytes += b.readableBytes();
                    assertTrue(b.readableBytes() <= StormFormationDelivery.byteBound(frame));
                    assertEquals(frame,Frame.CODEC.decode(b));
                    assertFalse(b.isReadable());
                    received += frame.seats().size();
                }
                assertTrue(bytes <= StormFormationDelivery.BUDGET);
                sent.clear();
            }
        } finally { b.release(); }
        assertEquals(MAX_SEATS, received);
        assertEquals(69, index);
    }

    @Test void phaseChangeCancellationAndOrderedDeltas() {
        var delivery = new StormFormationDelivery();
        var sent = new ArrayList<Frame>();
        var seat = new Seat(0, Vec3.ZERO, 1, 0);
        delivery.offer(create(GATHER,1,Collections.nCopies(2400,seat)), sent::add);
        delivery.drain(id,sent::add);
        assertTrue(delivery.pending());
        sent.clear();
        delivery.offer(create(CARRY,2,List.of(seat)), sent::add);
        delivery.offer(create(CARRY,3,List.of(seat)).withSeats(true,0,1,List.of(seat)),sent::add);
        delivery.drain(id,sent::add);
        assertEquals(List.of(2,3), sent.stream().map(Frame::revision).toList());
        delivery.offer(create(CARRY,4,List.of(seat)), sent::add);
        delivery.offer(create(LAUNCH,5,List.of()), sent::add);
        assertEquals(LAUNCH,sent.getLast().phase());
        assertFalse(delivery.pending());
        delivery.offer(create(GATHER,6,List.of(seat)), sent::add);
        delivery.drain(new StormIdentity(id.dimension(),8),sent::add);
        assertFalse(delivery.pending());
        assertEquals(3,sent.size());
    }

    @Test void changingRevisionCannotStarveAnInFlightFullSnapshot() {
        var queue = new StormFormationDelivery();
        var sent = new ArrayList<Frame>();
        var seats = Collections.nCopies(2400,new Seat(0,Vec3.ZERO,1,0));
        queue.offer(create(GATHER,1,seats),sent::add);
        queue.drain(id,sent::add);
        queue.offer(create(GATHER,2,seats),sent::add);
        queue.offer(create(GATHER,3,seats),sent::add);
        while (queue.pending()) queue.drain(id,sent::add);
        assertEquals(List.of(0,1,2,3,4),sent.stream().filter(f->f.revision()==1).map(Frame::part).toList());
        assertTrue(sent.stream().noneMatch(f->f.revision()==2));
        assertTrue(sent.stream().anyMatch(f->f.revision()==3));
    }

    @Test void dynamicHelixReconstructsExactTrajectoryAndRejectsReplays() {
        var center = new Vec3(12345.123456789,84.125,-300.012345);
        var axis = new Vec3(3,1,4).normalize();
        var roster = new AllayHelix.Selection(1,4,new int[4096],new int[]{2048,4096});
        var start = HelixGatherFrame.initial(center,axis,Vec3.ZERO);
        var next = start.next(center.add(7,0,3),Vec3.ZERO);
        var flight = AllayHelix.linearFlight(roster,center,axis,123.345678912,4);
        var plan = new ClientboundStormWavePacket(9,87,0,1,1,5,2,2048,0,4,4,90,0,128,0,32,
                roster.members(),new float[6],new float[8],StormAttack.HELIX,1,roster.ends(),0,0,0,0,1,0,0,flight)
                .withGatherFrames(new HelixGatherFrame[]{start});
        var aim = new StormWaveUpdate.Aim(center,axis,123.345678912,.25f,next);
        var update = new StormWaveUpdate(9,87,1,1,false,4,DomeGatherState.EMPTY,aim);
        var b = buffer();
        try {
            StormWaveUpdate.CODEC.encode(b,update);
            int size = b.readableBytes();
            assertTrue(size <= 215);
            var decoded = StormWaveUpdate.CODEC.decode(b);
            assertFalse(b.isReadable());
            var merged = decoded.merge(plan);
            assertEquals(2,merged.gatherFrames().length);
            assertArrayEquals(flight.samples(),merged.helix().samples());
            assertArrayEquals(flight.controls(),merged.helix().controls());
            assertNull(decoded.merge(merged));
            assertNull(decoded.merge(null));
            assertNull(new StormWaveUpdate(9,88,1,1,false,4,DomeGatherState.EMPTY,aim).merge(plan));
            b.clear();
            ClientboundStormWavePacket.STREAM_CODEC.encode(b,merged);
            assertTrue(size*5 < b.readableBytes());
            System.out.println("Helix fixture bytes: full="+b.readableBytes()+" dynamic="+size);
        } finally { b.release(); }
    }

    @Test void domeUpdatesRequireMatchingPlanAndMonotoneFlowClocks() {
        var pauses = new float[DomeGatherState.FLOWS];
        Arrays.fill(pauses,-1);
        pauses[3]=1.25f;
        var flow = new DomeGatherState(pauses);
        var plan = new ClientboundStormWavePacket(9,87,0,1,1,5,1,12288,0,4,4,64.25f,0,128,0,32,
                new int[12288],new float[6],new float[4],StormAttack.DOME,1,new int[]{12288},0,0,0,0,1,0,0);
        var b = buffer();
        try {
            StormWaveUpdate.CODEC.encode(b,new StormWaveUpdate(9,87,1,-1,false,4,flow,null));
            var merged = StormWaveUpdate.CODEC.decode(b).merge(plan);
            assertEquals(1.25f,merged.gatherFlows().pausedAt(3));
            assertNull(new StormWaveUpdate(9,87,1,-1,false,4,DomeGatherState.EMPTY,null).merge(merged));
            var locked = new StormWaveUpdate(9,87,1,1,true,3,flow,null).merge(merged);
            assertTrue(locked.locked());
            assertEquals(63.25f,locked.diveUntilSec());
        } finally { b.release(); }
    }
}
