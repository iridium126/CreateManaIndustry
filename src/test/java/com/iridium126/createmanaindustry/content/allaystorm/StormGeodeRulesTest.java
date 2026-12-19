package com.iridium126.createmanaindustry.content.allaystorm;

import static org.junit.jupiter.api.Assertions.*;

import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

class StormGeodeRulesTest {
    @Test
    void wheelTurnsFollowTheDriveAcrossZero() {
        assertEquals(20f, StormGeodePackets.Parcel.turn(350,10,64));
        assertEquals(-20f, StormGeodePackets.Parcel.turn(10,350,-64));
        assertEquals(-340f, StormGeodePackets.Parcel.turn(350,10,-64));
        assertEquals(27, StormGeodePackets.Parcel.ticks(-360,-64));
    }

    @Test void connectedWheelsRelayWithoutCrossingIncompatibleDrives() {
        var nodes=new ArrayList<StormRoutes.Wheel>();
        for (int i=0;i<7;i++) nodes.add(new StormRoutes.Wheel(UUID.randomUUID(),
                new net.minecraft.world.phys.Vec3(i*10,0,0),i==6 ? 0 : i==5 ? 256 : -256));
        var routes=new StormRoutes(nodes);
        assertEquals(-1,routes.next(0,5));
        assertEquals(-1,routes.next(0,6));
        assertTrue(routes.next(0,4)>0 && routes.next(0,4)<4);
        for (int i=0;i<5;i++) for (int j=0;j<5;j++) {
            int pos=i;
            for (int steps=0;steps<5 && pos!=j;steps++) pos=routes.next(pos,j);
            assertEquals(j,pos);
        }
    }

    @Test void chainSnapshotUsesLocalEndpointsAndOneClock() {
        var identity=new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"),29);
        var a=UUID.randomUUID();
        var b=UUID.randomUUID();
        for (int speed : new int[]{-256,256,0}) {
            var link=new StormGeodePackets.Link(identity,a,new BlockPos(-2,7,4),b,new BlockPos(3,-3,1),
                    speed,java.util.List.of(new StormGeodePackets.Parcel(17,8_000_000_000L,175,true,
                            ResourceLocation.withDefaultNamespace("box"),StormGeodePackets.Leg.WAIT,
                            75,-110,3,new BlockPos(-3,-4,0))));
            var bytes=new RegistryFriendlyByteBuf(Unpooled.buffer(),RegistryAccess.EMPTY,ConnectionType.OTHER);
            try {
                StormGeodePackets.Link.CODEC.encode(bytes,link);
                assertTrue(bytes.readableBytes()<=144);
                assertEquals(link,StormGeodePackets.Link.CODEC.decode(bytes));
                assertFalse(bytes.isReadable());
            } finally { bytes.release(); }
        }
    }

    @org.junit.jupiter.api.Test void releasedWorkerReusedInSameRevisionNeedsSnapshot() {
        var delta = new ArrayList<StormGeodePackets.Seat>();
        delta.add(new StormGeodePackets.Seat(65535, Vec3.ZERO,0,1,2,StormGeodePackets.RELEASED,List.of()));
        for (int i=2;i<=480;i++) delta.add(new StormGeodePackets.Seat(i,Vec3.ZERO,0,i));
        assertTrue(StormGeodePackets.uniqueCrew(delta));
        delta.add(new StormGeodePackets.Seat(65535, Vec3.ZERO,0,481,3,StormGeodePackets.CHASE,List.of()));
        assertFalse(StormGeodePackets.uniqueCrew(delta));
    }

    @Test void initialSnapshotSeedsOnlyTheSameOccupiedAssignment() {
        var occupied = new StormGeodePackets.Seat(7, Vec3.ZERO, 0, 3, 1, StormGeodePackets.OCCUPIED, List.of());
        var chase = new StormGeodePackets.Seat(9, Vec3.ZERO, 0, 4, 1, StormGeodePackets.CHASE, List.of());
        var snapshot = new StormGeodePackets.Frame(new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 2),
                8, StormGeodePackets.CARRY, UUID.randomUUID(), Vec3.ZERO, Vec3.ZERO, Vec3.ZERO,
                4, 5, 0, 1, true, List.of(occupied, chase));
        var initial = snapshot.initialOccupants();
        assertEquals(Set.of(occupied), initial);
        assertFalse(initial.contains(new StormGeodePackets.Seat(7, Vec3.ZERO, 0, 3, 2, StormGeodePackets.OCCUPIED, List.of())));
        assertFalse(initial.contains(new StormGeodePackets.Seat(7, Vec3.ZERO, 0, 4, 1, StormGeodePackets.OCCUPIED, List.of())));
    }

    @Test void airborneSlotsSurviveSerializationWithoutRevivingDeadOrReservedMembers() {
        var lanes = new ArrayList<StormGeodeAttack.CarrySeat>();
        for (int x = -3; x < 3; x++) lanes.add(StormGeodeAttack.seatAt(BlockPos.asLong(x, -2, 1)));
        var orbit = new StormGeodeMotion.Orbit(52, .15, 1, 2, -1);
        for (var phase : List.of(StormGeodePackets.LIFT, StormGeodePackets.CARRY)) {
            var flight = new StormGeodeFlight(phase, 40, Vec3.ZERO, new Vec3(0, 75, 0), 6, 8,
                    phase == StormGeodePackets.CARRY ? orbit : null, lanes, new int[]{9, 2, 3, 9, 100, -1});
            var saved = flight.save(11);
            assertNull(StormGeodeFlight.load(saved, 12));
            var restored = StormGeodeFlight.load(saved.copy(), 11);
            assertEquals(lanes, restored.seats());
            assertEquals(flight.orbit(), restored.orbit());
            assertEquals(40, restored.started());
            var reserved = new BitSet();
            reserved.set(3);
            var dead = new BitSet();
            dead.set(2);
            assertEquals(BitSet.valueOf(new long[]{1}), restored.reserve(100, dead, reserved));
            assertArrayEquals(new int[]{9, -1, -1, -1, -1, -1}, restored.crew());
            assertEquals(2, reserved.cardinality());
            saved.remove("Cells");
            assertNull(StormGeodeFlight.load(saved, 11));
        }
    }

    @Test void ninetyPercentOfReachableSeatsMustBeReadyRoundedUp() {
        assertFalse(StormGeodeAttack.crewReady(0, 0));
        assertFalse(StormGeodeAttack.crewReady(8, 10));
        assertTrue(StormGeodeAttack.crewReady(9, 10));
        assertFalse(StormGeodeAttack.crewReady(9, 11));
        assertTrue(StormGeodeAttack.crewReady(10, 11));
        assertFalse(StormGeodeAttack.clearOfMouth(81, 80));
        assertTrue(StormGeodeAttack.clearOfMouth(81.000001, 80));
    }

    @Test void nearestObserverAloneConfirmsLiveReachableSeats() {
        var a = new UUID(0, 1);
        var b = new UUID(0, 2);
        var positions = Map.of(a, Vec3.ZERO, b, new Vec3(10, 0, 0));
        var reports = Map.of(a, BitSet.valueOf(new long[]{511}), b, new BitSet());
        var seats = BitSet.valueOf(new long[]{1023});
        int[] members = java.util.stream.IntStream.range(0, 10).toArray();
        for (int x : new int[]{0, 5, 10}) {
            var elected = StormArrival.nearest(Set.of(b, a), new Vec3(x, 0, 0), positions::get);
            var live = StormArrival.live(reports.get(elected), seats, members, new BitSet());
            assertEquals(x <= 5, StormGeodeAttack.crewReady(live.cardinality(), 10));
        }
        members[1] = -1;
        assertEquals(7, StormArrival.live(reports.get(a), seats, members, BitSet.valueOf(new long[]{4})).cardinality());
    }

    @Test void taskAuthorityAndTimeoutUseActiveTicks() {
        var a = new UUID(0, 1);
        var b = new UUID(0, 2);
        var work = new StormArrival.Work() {
            public boolean valid() { return true; }
            public int replacement(int expired) { return expired + 1; }
            public void finish(StormArrival.Result result, int member, Vec3 seat, Vec3 port) {}
        };
        var job = new StormArrival.Dispatch(3, StormArrival.Role.CRANK, Vec3.ZERO, Vec3.ZERO, work);
        job.elect(a);
        job.report(a, true);
        job.elect(null);
        for (int i = 0; i < 700; i++)
            assertEquals(StormArrival.Result.WAITING, job.advance(true, Vec3.ZERO, Vec3.ZERO));
        job.elect(b);
        job.report(a, true);
        for (int i = 0; i < 599; i++)
            assertEquals(StormArrival.Result.WAITING, job.advance(true, Vec3.ZERO, Vec3.ZERO));
        job.elect(a);
        job.report(a, true);
        assertEquals(StormArrival.Result.TIMEOUT, job.advance(true, new Vec3(1.01, 0, 0), Vec3.ZERO));
        assertTrue(job.retry(42));
        assertEquals(4, job.member);
        assertEquals(0, job.ticks);
        assertFalse(job.seated);
        for (var role : StormArrival.Role.values()) {
            var point = new Vec3(1,0,0);
            var test = new StormArrival.Dispatch(4, role, Vec3.ZERO, point, work);
            var assignment = test.assignment(7, StormGeodePackets.CHASE);
            boolean range = role == StormArrival.Role.STORAGE;
            assertEquals(range ? Vec3.ZERO : point, assignment.local());
            assertEquals(range ? StormGeodePackets.APPROACH : StormGeodePackets.CHASE, assignment.state());
            assertEquals(StormGeodePackets.RELEASED, test.assignment(7, StormGeodePackets.RELEASED).state());
            test.elect(a);
            test.report(a, true);
            var reach = role == StormArrival.Role.CRANK || role == StormArrival.Role.BURNER ? 1 : 8;
            assertEquals(StormArrival.Result.WAITING, test.advance(true, new Vec3(reach+.01,0,0), Vec3.ZERO));
            assertEquals(StormArrival.Result.ARRIVED, test.advance(true, new Vec3(reach,0,0), Vec3.ZERO));
            assertEquals(StormArrival.Result.INVALID, test.advance(false, Vec3.ZERO, Vec3.ZERO));
        }
    }

    @Test void thousandsOfCandidatesAcrossSitesShareOneChaseBudget() {
        var budget = new StormGeodeAttack.ChaseBudget();
        var sites = new Object[]{new Object(), new Object(), new Object(), new Object()};
        int[] grants = new int[sites.length];
        for (int tick = 0; tick < 8; tick++) {
            for (int site = 0; site < sites.length; site++) {
                int grant = budget.claim(sites[site], 1024 - grants[site]);
                assertTrue(grant <= 16);
                grants[site] += grant;
                assertTrue(budget.occupied() <= 64);
            }
        }
        assertEquals(64, java.util.Arrays.stream(grants).sum());
        for (var site : sites) assertEquals(0, budget.claim(site, 1024));
        budget.release();
        assertEquals(0, budget.claim(sites[2], 1));
        assertEquals(1, budget.claim(sites[3], 1));
        budget.release();
        assertEquals(0, budget.claim(sites[3], 1));
        assertEquals(1, budget.claim(sites[0], 1));
        assertEquals(64, budget.occupied());
    }

    @Test void chaseBudgetHonorsConfigChangesWhilePermitsAreOccupied() {
        int previous = ServerConfig.stormGeodeMaxPursuers;
        var budget = new StormGeodeAttack.ChaseBudget();
        var first = new Object();
        var second = new Object();
        try {
            ServerConfig.stormGeodeMaxPursuers = 256;
            for (int batch = 0; batch < 9; batch++) {
                assertTrue(budget.claim(first, 1024) <= 16);
                assertTrue(budget.claim(second, 1024) <= 16);
            }
            assertEquals(256, budget.occupied());
            assertEquals(0, budget.claim(first, 1024));

            ServerConfig.stormGeodeMaxPursuers = 33;
            assertTrue(budget.deferIfFull(second));
            assertEquals(0, budget.claim(second, 1024));
            for (int occupied = 256; occupied > 33; occupied--) budget.release();
            assertTrue(budget.deferIfFull(second));
            budget.release();
            assertFalse(budget.deferIfFull(first));
            assertEquals(0, budget.claim(first, 1024));
            assertEquals(1, budget.claim(second, 1024));
            assertEquals(33, budget.occupied());
        } finally {
            ServerConfig.stormGeodeMaxPursuers = previous;
        }
    }

    @Test void staticShaftRoutesUseTheSeatColumnOrDetourAroundTheShell() {
        var center = new Vec3(.5, 4, .5);
        var bounds = new AABB(-3, 0, -3, 3, 5, 3);
        var seat = new Vec3(.5, .5, .5);
        var straight = new StormGeodeApproach(box -> true, bounds, center, 3, 4, BlockPos.ZERO);
        assertEquals(List.of(), straight.route(seat));
        var shell = new AABB(0, 2, 0, 1, 3, 1);
        var around = new StormGeodeApproach(box -> !box.intersects(shell), bounds, center, 3, 4, BlockPos.ZERO);
        assertFalse(around.route(seat).isEmpty());
        var barrier = new AABB(-4, 2, -4, 4, 3, 4);
        var blocked = new StormGeodeApproach(box -> !box.intersects(barrier), bounds, center, 3, 4, BlockPos.ZERO);
        assertNull(blocked.route(seat));
    }

    @Test void shaftCoverageIncludesTheStarfallEdgeAndDistantDrilling() {
        var identity = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 7);
        var well = new StormGeodeAttack.Well(42, new Vec3(16, -31, 0), new Vec3(16, 61, 0), 6);
        assertTrue(well.visible(Vec3.ZERO, 10, false));
        assertFalse(well.visible(Vec3.ZERO, 9.99, false));
        assertTrue(well.visible(new Vec3(200, 0, 0), 10, true));
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            for (boolean open : List.of(true, false)) {
                var frame = well.message(identity, open);
                StormGeodePackets.Frame.CODEC.encode(bytes, frame);
                assertEquals(frame, StormGeodePackets.Frame.CODEC.decode(bytes));
                assertTrue(frame.seats().isEmpty());
            }
        } finally {
            bytes.release();
        }
    }

    @Test void excavationReleaseIncludesTheShaftMouthAndRadius() {
        var identity = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 1);
        var shaft = new StormGeodePackets.Shaft(new Vec3(-12.5, 61, 8.5), 6);
        var release = new ClientboundStormRingPacket.Frame(0, 1, StormRingGeometry.END, true, 0,
                Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, new int[0], null, shaft);
        var ordinary = new ClientboundStormRingPacket.Frame(1, 2, StormRingGeometry.END, false, 0,
                Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO, new int[0], null);
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            ClientboundStormRingPacket.STREAM_CODEC.encode(bytes, new ClientboundStormRingPacket(identity, 20, List.of(release, ordinary)));
            var decoded = ClientboundStormRingPacket.STREAM_CODEC.decode(bytes);
            assertEquals(shaft, decoded.frames().getFirst().shaft());
            assertNull(decoded.frames().getLast().shaft());
        } finally {
            bytes.release();
        }
    }

    @Test void glassCrankEntryUsesLocalMotionAndSurvivesDeltaCodec() {
        var identity = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 1);
        var entry = new StormGeodePackets.Entry(new Vec3(-4.5,2.5,.5),123);
        var seat = new Vec3(1.5,2.5,.5);
        assertEquals(6,entry.duration(seat));
        assertEquals(entry.from(),entry.position(seat,121));
        assertEquals(new Vec3(-1.5,2.5,.5),entry.position(seat,126));
        assertEquals(seat,entry.position(seat,130));
        var frame = new StormGeodePackets.Frame(identity,7,StormGeodePackets.CARRY,java.util.UUID.randomUUID(),
                Vec3.ZERO,Vec3.ZERO,Vec3.ZERO,5,5,0,12,false,true,0,1,
                List.of(new StormGeodePackets.Seat(3,seat,0,4,2,StormGeodePackets.OCCUPIED,List.of(),entry)));
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            StormGeodePackets.Frame.CODEC.encode(bytes,frame);
            assertTrue(bytes.readableBytes()<=StormGeodeDelivery.byteBound(frame));
            assertEquals(frame,StormGeodePackets.Frame.CODEC.decode(bytes));
            assertEquals(0,bytes.readableBytes());
        } finally { bytes.release(); }
    }

    @Test void snapshotKeepsTheAssignmentGenerationAndSparseSeatLanes() {
        var identity = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 1);
        var frame = new StormGeodePackets.Frame(identity, 7, StormGeodePackets.GATHER, null,
                new Vec3(8, 49, 12), new Vec3(8, 63, 12), Vec3.ZERO, 4, 5, 0, 12, true,
                List.of(new StormGeodePackets.Seat(3, new Vec3(.5, -.5, .5), 1, 2, 3,
                                StormGeodePackets.APPROACH, List.of(17, 23)),
                        new StormGeodePackets.Seat(1, new Vec3(-.5, .5, -.5), 5, StormGeodePackets.MAX_SEATS - 1)));
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            StormGeodePackets.Frame.CODEC.encode(bytes, frame);
            assertEquals(frame, StormGeodePackets.Frame.CODEC.decode(bytes));
            var ready = new StormGeodePackets.Ready(identity,
                    List.of(new StormGeodePackets.Arrival(7, 12, new long[]{2, 1})));
            StormGeodePackets.Ready.CODEC.encode(bytes, ready);
            var decoded = StormGeodePackets.Ready.CODEC.decode(bytes);
            assertEquals(identity, decoded.identity());
            assertEquals(12, decoded.arrivals().getFirst().revision());
            assertArrayEquals(new long[]{2, 1}, decoded.arrivals().getFirst().seats());
            assertEquals(0, bytes.readableBytes());
        } finally {
            bytes.release();
        }
    }

    @Test void connectedBasaltNeighborsShareOneSeatAtTheAirBlockCenter() {
        var east = BlockPos.ZERO.east();
        var south = BlockPos.ZERO.south();
        var blocks = List.of(east, south);
        var seats = StormGeodeAttack.surface(blocks, blocks, BlockPos.ZERO);
        assertEquals(10, seats.size());
        assertEquals(1, seats.stream().filter(seat -> seat.local().equals(Vec3.atCenterOf(BlockPos.ZERO))).count());
        var withCargo = StormGeodeAttack.surface(List.of(east, south, BlockPos.ZERO), blocks, BlockPos.ZERO);
        assertEquals(9, withCargo.size());
    }

    @Test void enclosedAirDoesNotGetSeatsEvenWhenItsWallsIncludeBasalt() {
        var north = BlockPos.ZERO.north();
        var walls = new ArrayList<BlockPos>();
        for (var direction : Direction.values()) walls.add(BlockPos.ZERO.relative(direction));
        var enclosed = StormGeodeAttack.surface(walls, List.of(north), BlockPos.ZERO);
        assertFalse(enclosed.stream().anyMatch(seat -> seat.local().equals(Vec3.atCenterOf(BlockPos.ZERO))));
        walls.remove(BlockPos.ZERO.above());
        var open = StormGeodeAttack.surface(walls, List.of(north), BlockPos.ZERO);
        assertTrue(open.stream().anyMatch(seat -> seat.local().equals(Vec3.atCenterOf(BlockPos.ZERO))));
    }

    @Test void searchRangeIsHorizontalAndIncludesItsBoundary() {
        Vec3 storm = new Vec3(4.5, 128, -40.5);
        assertTrue(StormGeodeSeed.inRange(storm.add(128, -190, 0), storm));
        assertTrue(StormGeodeSeed.inRange(storm.add(0, 190, -128), storm));
        assertFalse(StormGeodeSeed.inRange(storm.add(128, 0, 1), storm));
    }

    @Test void eachNaturalLayerMustMeetItsOwnThreshold() {
        int[] baseline = {0, 102, 125, 200};
        assertTrue(StormGeodeSeed.complete(baseline, new int[]{0, 51, 63, 100}));
        assertFalse(StormGeodeSeed.complete(baseline, new int[]{0, 102, 125, 99}));
        assertFalse(StormGeodeSeed.complete(baseline, new int[]{0, 50, 125, 200}));
    }

    @Test void amethystCountControlsBlastPower() {
        assertEquals(10, StormGeodeSeed.power(0), .0001);
        assertEquals(10, StormGeodeSeed.power(128), .0001);
        assertEquals(11.439732, StormGeodeSeed.power(257), .0001);
        assertEquals(15, StormGeodeSeed.power(576), .0001);
        assertEquals(20, StormGeodeSeed.power(1024), .0001);
        assertEquals(20, StormGeodeSeed.power(4096), .0001);
    }

    @Test void ballisticImpulseReachesTheExactLockedPositionWithDrag() {
        Vec3 from = new Vec3(37, 153, 63), goal = new Vec3(80, 72, 86);
        for (double drag : new double[]{0, .04, .25}) {
            var shot = StormGeodeMotion.solve(from, goal, new Vec3(0, -9.81, 0), drag, .0125, 5.1, 75);
            assertNotNull(shot);
            assertEquals(0, from.add(shot.displacementAt(shot.steps())).distanceTo(goal), 1e-7);
        }
        assertNull(StormGeodeMotion.solve(from, goal, new Vec3(0, -9.81, 0), 0, .0125, .2, 13));
    }

    @Test void ballisticRankingUsesThreeDimensionalFeetDistanceWithoutACutoff() {
        Vec3 from = new Vec3(0, 24, 0), feet = new Vec3(20, 1, 0), gravity = new Vec3(0, -9.81, 0);
        var chosen = StormGeodeBallistics.select(from, feet, feet, gravity, .04, .05, shot -> switch (shot.steps()) {
            case 40 -> feet.add(0, 30, 0);
            case 55, 70 -> feet.add(20, 0, 0);
            default -> null;
        });
        assertNotNull(chosen);
        assertEquals(55, chosen.steps(), "Equal predictions should use the shorter flight");
        assertNull(StormGeodeBallistics.select(from, feet, feet, gravity, .04, .05, unused -> null));
    }

    @Test void continuousEnvelopeSweepDetectsSideAndPartialHeightContacts() {
        var box = new AABB(-1, 10, -1, 1, 12, 1);
        assertEquals(.25, StormGeodeBallistics.contactTime(box, new Vec3(4, 0, 0),
                new AABB(2, 11, 0, 3, 12, 1)), 1e-9);
        assertEquals(.375, StormGeodeBallistics.contactTime(box, new Vec3(0, -4, 0),
                new AABB(0, 8, 0, 1, 8.5, 1)), 1e-9);
        assertTrue(Double.isNaN(StormGeodeBallistics.contactTime(box, new Vec3(-4, 0, 0),
                new AABB(1, 11, 0, 2, 12, 1))), "A separating touch is not an impact");
    }

    @Test void tiltedOrbitReversesWithTheStormSpin() {
        var positive = new StormGeodeMotion.Orbit(50, .2, .3, .4, 1);
        var negative = new StormGeodeMotion.Orbit(50, .2, .3, .4, -1);
        assertEquals(positive.offset(0), negative.offset(0));
        assertEquals(0, positive.offset(-3).distanceTo(negative.offset(3)), 1e-12);
        assertEquals(50, positive.offset(17).length(), 1e-12);
        assertNotEquals(positive.offset(3).y, negative.offset(3).y);
    }

    @Test void orbitTimeoutUsesTheLastReadyTickAfterAcquisition() {
        assertTrue(StormGeodeAttack.withinOrbit(Vec3.ZERO, new Vec3(0, 11.99, 0)));
        assertFalse(StormGeodeAttack.withinOrbit(Vec3.ZERO, new Vec3(0, 12, 0)));
        long started = 20;
        assertFalse(StormGeodeAttack.orbitExpired(1220, started, -1));
        assertTrue(StormGeodeAttack.orbitExpired(1221, started, -1));
        assertFalse(StormGeodeAttack.orbitExpired(3200, started, 2000));
        assertTrue(StormGeodeAttack.orbitExpired(3201, started, 2000));
        assertFalse(StormGeodeAttack.orbitExpired(3300, started, 2100));
        assertTrue(StormGeodeAttack.orbitExpired(3301, started, 2100));
    }

    @Test void shaftRimIsExactlyOneExteriorLayerIncludingCornersAcrossChunks() {
        var order = new StormDrillOrder(new Vec3(-3.2, 25, 12.8), 3.4);
        var expected = new java.util.HashSet<BlockPos>();
        for (var column : order.columns())
            for (var neighbour : BlockPos.betweenClosed(column.offset(-1, 0, -1), column.offset(1, 0, 1)))
                expected.add(neighbour.immutable());
        expected.removeAll(order.columns());
        assertEquals(expected.size(), order.rim().size());
        assertEquals(expected, new java.util.HashSet<>(order.rim()));
    }

    @Test void drillOrderCoversNegativeColumnsAndKeepsItsCursorAcrossLayers() {
        var shaft = new Vec3(-11.5, 25, -7.5);
        var order = new StormDrillOrder(shaft, 9);
        var expected = new java.util.HashSet<BlockPos>();
        for (int x = -21; x <= -2; x++) for (int z = -17; z <= 2; z++)
            if ((x + .5 - shaft.x) * (x + .5 - shaft.x) + (z + .5 - shaft.z) * (z + .5 - shaft.z) <= 81)
                expected.add(new BlockPos(x, 0, z));
        var columns = order.columns();
        assertEquals(expected.size(), columns.size());
        assertEquals(expected, new java.util.HashSet<>(columns));
        for (int i = 1; i < columns.size(); i++) {
            var previous = columns.get(i - 1);
            var next = columns.get(i);
            if (Math.floorMod(previous.getX() - next.getX(), 5) == 0
                    && Math.floorMod(previous.getZ() - next.getZ(), 5) == 0)
                assertTrue(previous.distSqr(next) >= 25);
        }
        // A failed attempt leaves the same first candidate. A dispatch skips it,
        // and a deeper target in the completed column joins the back of the cycle.
        assertEquals(0, order.priority(columns.getFirst()));
        assertEquals(2, order.priority(columns.get(2).atY(19)));
        order.dispatched(columns.get(2).atY(19));
        assertEquals(0, order.priority(columns.get(3).atY(18)));
        assertEquals(columns.size() - 1, order.priority(columns.get(2).atY(17)));
        order.dispatched(columns.getLast());
        assertEquals(0, order.priority(columns.getFirst().atY(16)));
    }

    @Test void retainedGeodesStillReserveSlotsAfterSavingAndLoading() {
        var saved = new StormGeodeData();
        var dimension = net.minecraft.resources.ResourceLocation.withDefaultNamespace("overworld");
        for (int i = 0; i < 32; i++)
            saved.add(new java.util.UUID(0, i), dimension, new net.minecraft.core.BlockPos(i, -32, 0));
        var restored = StormGeodeData.load(saved.save(new net.minecraft.nbt.CompoundTag(), null), null);
        assertEquals(saved.bodies, restored.bodies);
        assertEquals(0, restored.free(32, 0));
        assertEquals(0, restored.free(64, 32));
        assertEquals(31, restored.free(64, 1));
        restored.remove(new java.util.UUID(0, 0));
        assertEquals(1, restored.free(32, 0));
    }

    @Test void preferEmptyThenRedundantThenIrreplaceable() {
        int redundant=StormGeodeAttack.loss(3,3,false);
        assertTrue(StormGeodeAttack.loss(0,3,false)<redundant);
        assertTrue(redundant<StormGeodeAttack.loss(1,0,false));
        assertTrue(redundant<StormGeodeAttack.loss(1,1,true));
        assertTrue(StormGeodeAttack.loss(1,0,false)<StormGeodeAttack.loss(3,0,false));
    }
}
