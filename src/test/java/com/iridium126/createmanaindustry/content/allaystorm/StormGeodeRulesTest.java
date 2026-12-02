package com.iridium126.createmanaindustry.content.allaystorm;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

class StormGeodeRulesTest {
    @Test void threeQuartersOfSeatsMustBeReadyRoundedUp() {
        assertFalse(StormGeodeAttack.crewReady(2, 4));
        assertTrue(StormGeodeAttack.crewReady(3, 4));
        assertFalse(StormGeodeAttack.crewReady(3, 5));
        assertTrue(StormGeodeAttack.crewReady(4, 5));
    }

    @Test void midLiftSnapshotKeepsTheOriginalHeightAndSparseSeatLanes() {
        var identity = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 1);
        var frame = new StormGeodePackets.Frame(identity, 7, StormGeodePackets.LIFT, new UUID(0, 1),
                new Vec3(8, 49, 12), new Vec3(8, 63, 12), Vec3.ZERO, Vec3.ZERO,
                4, 5, 51, 0, List.of(new StormGeodePackets.Seat(3, new Vec3(.5, -.5, .5), 1, 2),
                        new StormGeodePackets.Seat(1, new Vec3(-.5, .5, -.5), 5, StormGeodePackets.MAX_SEATS - 1)));
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            StormGeodePackets.Frame.CODEC.encode(bytes, frame);
            assertEquals(frame, StormGeodePackets.Frame.CODEC.decode(bytes));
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

    @Test void shellSizeControlsBlastPower() {
        assertEquals(12, StormGeodeSeed.power(481), .0001);
        assertEquals(16, StormGeodeSeed.power(2304), .0001);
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

    @Test void tiltedOrbitReversesWithTheStormSpin() {
        var positive = new StormGeodeMotion.Orbit(50, .2, .3, .4, 1);
        var negative = new StormGeodeMotion.Orbit(50, .2, .3, .4, -1);
        assertEquals(positive.offset(0), negative.offset(0));
        assertEquals(0, positive.offset(-3).distanceTo(negative.offset(3)), 1e-12);
        assertEquals(50, positive.offset(17).length(), 1e-12);
        assertNotEquals(positive.offset(3).y, negative.offset(3).y);
    }

    @Test void orbitTimeoutUsesTheLastReadyTickAfterAcquisition() {
        long started = 20;
        assertFalse(StormGeodeAttack.orbitExpired(1220, started, -1));
        assertTrue(StormGeodeAttack.orbitExpired(1221, started, -1));
        assertFalse(StormGeodeAttack.orbitExpired(2100, started, 2000));
        assertTrue(StormGeodeAttack.orbitExpired(2101, started, 2000));
        assertFalse(StormGeodeAttack.orbitExpired(2200, started, 2100));
        assertTrue(StormGeodeAttack.orbitExpired(2201, started, 2100));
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
}
