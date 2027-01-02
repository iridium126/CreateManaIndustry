package com.iridium126.createmanaindustry.content.allaystorm;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.junit.jupiter.api.Test;

class TrialChamberTest {
    @Test void shaftTracksTheActualSweepAndSurvivesLift() {
        var q = new TrialChamberGeometry(List.of(new BlockPos(-7,-32,0), new BlockPos(-7,-19,0),
                new BlockPos(10,-22,0), new BlockPos(10,-20,15)));
        var rock = new BlockPos(-7,14,0);
        var edge = new BlockPos(-11,3,0);
        q.set(rock,true);
        q.set(edge,true);
        var grid = new StormProjectedShaft(q,75);
        var all = grid.patch(true);
        var words = all.values();
        int index = -all.z()*all.width()-7-all.x();
        int bias = StormShaftPackets.BIAS;
        assertEquals(15+bias,words[index]);
        assertEquals(0,words[index-4]);
        assertEquals(0,words[index+9]);
        grid.published();
        q.set(new BlockPos(-7,10,0),true);
        assertFalse(grid.pending(4));
        q.set(rock,false);
        q.set(edge,false);
        assertTrue(grid.pending(4));
        var patch = grid.patch(false);
        assertEquals(2,patch.values().length);
        patch.apply(words,new BitSet());
        assertEquals(11+bias,words[index]);
        assertEquals(q.at(edge).floor+bias,words[index-4]);
        q.set(new BlockPos(-7,10,0),false);
        assertEquals(-18+bias,grid.patch(true).values()[index]);
        var saved = new CompoundTag();
        grid.save(saved);
        var restored = StormProjectedShaft.load(saved);
        assertNotNull(restored);
        restored.departed();
        assertEquals(-32+bias,restored.patch(true).values()[index]);
        assertEquals(-18+bias,grid.patch(true).values()[index]);
    }

    @Test void projectedWellSnapshotsAndReentryAreIndependentOfCrewIds() {
        var q = new TrialChamberGeometry(List.of(new BlockPos(1,-10,2)));
        var well = new StormProjectedShaft(q, 85);
        var registry = new StormShaftRegistry();
        var id = new StormIdentity(ResourceLocation.parse("minecraft:overworld"),42);
        var frames = new ArrayList<StormFormationPackets.Frame>();
        var far = new Vec3(4096,0,0);
        registry.begin(id,true);
        registry.track(7,well,85);
        registry.publish(id,far,32768,frames::add);
        assertTrue(frames.removeFirst().grid().snapshot());
        q.set(new BlockPos(1,40,2), true);
        registry.publish(id,far,32768,frames::add);
        assertFalse(frames.removeFirst().grid().snapshot());
        registry.snapshot(id,frames::add);
        assertTrue(frames.removeFirst().grid().snapshot());
        registry.begin(id,true);
        registry.publish(id,far,32768,frames::add);
        assertEquals(StormFormationPackets.SHAFT_CLOSE,frames.removeFirst().phase());
        registry.publish(id,Vec3.ZERO,32768,frames::add);
        assertEquals(7,frames.removeFirst().id());
        registry.cancel(7);
        registry.publish(id,Vec3.ZERO,32768,frames::add);
        assertEquals(StormFormationPackets.SHAFT_CLOSE,frames.removeFirst().phase());
        registry.begin(id,false);
        registry.snapshot(id,frames::add);
        assertTrue(frames.isEmpty());
    }

    @Test void sweepingAnLIncludesGapsAndCutsTheEdgesWithoutMiningTheRectangle() {
        var blocks = new ArrayList<BlockPos>();
        for (int i = -12; i <= 12; i++) {
            blocks.add(new BlockPos(i, -22, -13));
            blocks.add(new BlockPos(13, -21, i));
        }
        blocks.add(new BlockPos(13, -12, 0));
        var q = new TrialChamberGeometry(blocks);
        for (var block : blocks) {
            q.set(block, true);
            assertFalse(q.swept(block));
            assertFalse(q.rock(block));
            assertTrue(q.swept(block.above(100)));
        }
        assertFalse(q.swept(new BlockPos(0, 64, 0)));
        assertTrue(q.swept(new BlockPos(13, -16, 0)));
        assertTrue(q.swept(new BlockPos(14, -22, 0)));
        assertFalse(q.swept(new BlockPos(14, -23, 0)));
        assertFalse(q.swept(new BlockPos(13, -22, 0)));
        var pos = new BlockPos(13, -16, 0);
        q.set(pos, true);
        q.set(pos, true);
        assertEquals(1, q.remaining());
        q.set(pos, false);
        assertEquals(0, q.remaining());
    }

    @Test void sphereSearchIgnoresHollowGroundAndReservedCraters() {
        var cargo = new ArrayList<BlockPos>();
        for (int x = 0; x < 110; x++) for (int z = 0; z < 25; z++) cargo.add(new BlockPos(x, -24, z));
        var quarry = new TrialChamberGeometry(cargo);
        var p = new BlockPos.MutableBlockPos();
        for (var c : quarry.order) for (int y = 5; y <= 35; y++)
            if (c.x < 26 || c.x > 90 || y == 35) quarry.set(p.set(c.x, y, c.z), true);
        var first = new SphereStrikePlanner(quarry, List.of());
        assertFalse(first.advance(0));
        while (!first.advance(Long.MAX_VALUE)) {}
        assertTrue(first.best().block().getX() < 26);
        assertTrue(SphereStrikePlanner.worthRound(first.best().gain(), first.best().gain()));
        var next = new SphereStrikePlanner(quarry, List.of(first.best().block()));
        while (!next.advance(Long.MAX_VALUE)) {}
        assertTrue(next.best().block().getX() > 89);
        assertFalse(SphereStrikePlanner.worthRound(40, first.best().gain()));
        assertFalse(SphereStrikePlanner.productive(0, first.best().gain()));
        assertFalse(SphereStrikePlanner.productive(30, first.best().gain()));
        assertTrue(SphereStrikePlanner.productive(first.best().gain(), first.best().gain()));
    }

    @Test void verticalShotDistinguishesTheSphereFromItsBoundingBoxAndDetectsTheLip() {
        var bottom = new BlockPos(0, -10, 0);
        var quarry = new TrialChamberGeometry(List.of(bottom));
        var aim = bottom.above(20);
        quarry.set(aim, true);
        var skipped = new SphereStrikePlanner(quarry, List.of(), null,
                it.unimi.dsi.fastutil.longs.LongSet.of(BlockPos.ZERO.asLong()));
        assertTrue(skipped.advance(Long.MAX_VALUE));
        assertNull(skipped.best());
        assertEquals(aim, quarry.contact(aim, (x, z) -> x == 4 && z == 4 ? 80 : -20));
        var lip = new BlockPos(4, 80, 0);
        assertTrue(quarry.at(lip).optional);
        quarry.set(lip, true);
        assertEquals(lip, quarry.contact(aim, null));
        assertEquals(1, quarry.remaining());
        assertFalse(quarry.swept(lip.offset(3, 0, 0)));
        quarry.set(aim, false);
        assertEquals(0, quarry.remaining());
        assertTrue(quarry.rock(lip));
    }

    @Test void reserveTheWholeVerticalFlightEvenWhenTheFloorIsDeep() {
        var first = new BlockPos(41, 160, -27);
        assertFalse(TrialExcavation.separateDrops(first, first.below(95)));
        assertFalse(TrialExcavation.separateDrops(first, first.offset(3, -64, 7)));
        assertTrue(TrialExcavation.separateDrops(first, first.offset(12, -64, 0)));
    }

    @Test void closedRoomAndForeignMaterialsDoNotCreateSeats() {
        var shell = new ArrayList<BlockPos>();
        for (var cell : BlockPos.betweenClosed(-2, -2, -2, 2, 2, 2)) {
            if (Math.max(Math.abs(cell.getX()), Math.max(Math.abs(cell.getY()), Math.abs(cell.getZ()))) == 2)
                shell.add(cell.immutable());
        }
        var geometry = new TrialChamberGeometry(shell);
        var brick = new BlockPos(2, 0, 0);
        var seats = geometry.exterior(List.of(brick));
        assertEquals(1, seats.size());
        assertEquals(brick.east(), seats.getFirst().cell());
        assertTrue(geometry.exterior(List.of()).isEmpty());
    }

    @Test void seatsAreExteriorUniqueAndFollowTheActualPrincipalAxis() {
        var cargo = new ArrayList<BlockPos>();
        for (int x = 0; x < 130; x++) for (int z = 0; z < 30; z++)
            cargo.add(new BlockPos(x + 50000, -24, x + z - 90000));
        var q = new TrialChamberGeometry(cargo);
        var heavy = q.exterior(cargo);
        assertTrue(heavy.size() >= cargo.size());
        assertEquals(Math.PI / 4, q.axis, .025);
        Set<BlockPos> seen = new HashSet<>();
        for (var seat : heavy) {
            var block = seat.cell();
            assertTrue(seen.add(block));
            assertTrue(q.swept(block));
            assertTrue(q.at(seat.entry()).roof < block.getY());
        }
    }

    @Test void invertedControllerLeavesYawFree() {
        var core = new Vec3(9, 100, 20);
        assertEquals(core.add(0, 64, 0), TrialMotion.goal(core));
        var q = new Quaterniond().rotationY(.7).rotateX(Math.PI);
        assertEquals(0, TrialMotion.turn(q, new Vec3(0, .55, 0), 0, 1.5).length(), 1e-6);
        assertTrue(TrialMotion.turn(new Quaterniond(), Vec3.ZERO, Math.PI / 2, .5).z > 0);
        assertTrue(TrialMotion.turn(new Quaterniond().rotationAxis(.2, 1, 0, 0), Vec3.ZERO, 0, 0).x < 0);
        var tilted = new Quaterniond().rotationAxis(Math.PI - .1, 1, 0, 0);
        assertTrue(TrialMotion.turn(tilted, Vec3.ZERO, 0, 1).x > 0);
    }

    @Test void savedQuarryAndAirborneChamberKeepOneOwnerAndNoProjectileOrbit() {
        var data = new StormStructureData();
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var dig = new StormStructureData.Dig(3, 42, 100);
        data.trial(dimension, dig);
        data.add(UUID.randomUUID(), dimension, BlockPos.ZERO);
        var restored = StormStructureData.load(data.save(new CompoundTag(), null), null);
        assertEquals(dig, restored.trials.get(dimension));
        assertEquals(1, restored.bodies.size());
        var flight = new StormBodyFlight(StormFormationPackets.CARRY, 200, Vec3.ZERO, new Vec3(0, 111, 0),
                84, 91, null, List.of(StormCarryCrew.seatAt(1), StormCarryCrew.seatAt(2)), new int[]{1, 2});
        var tag = flight.save(3);
        tag.putBoolean("Chamber", true);
        assertNull(StormBodyFlight.load(tag, 4));
        var loaded = StormBodyFlight.load(tag, 3);
        assertNotNull(loaded);
        assertNull(loaded.orbit());
        var registry = new StormMemberRegistry();
        registry.claim(8, 2);
        assertEquals(1, loaded.reserve(32768, new BitSet(), registry, 7).cardinality());
        assertTrue(registry.release(7, 1));
        assertTrue(registry.release(8, 2));
    }

    @Test void recruitmentUsesSurvivorsAndAvailability() {
        var storm = AllayStormData.create(BlockPos.ZERO, 32768, 0, 1);
        assertTrue(TrialExcavation.eligible(storm, true));
        assertFalse(TrialExcavation.eligible(storm, false));
        storm.dead.set(4);
        assertFalse(TrialExcavation.eligible(storm, true));
    }

    @Test void spawnProtectionIncludesCornersAndTheEntireColumn() {
        var spawn = new BlockPos(13, 120, -5);
        assertTrue(TrialExcavation.protectedSpawn(-3, 11, spawn, 16));
        assertFalse(TrialExcavation.protectedSpawn(-4, 11, spawn, 16));
        assertFalse(TrialExcavation.protectedSpawn(13, -5, spawn, 0));
        assertFalse(TrialExcavation.protectedSpawn(13, -5, null, 16));
    }

    @Test void trialObservationAndAbandonRangesAreFixedAndInclusive() {
        assertTrue(StormStructureController.withinTrialObservation(196, 0, 0, 0));
        assertTrue(StormStructureController.withinTrialObservation(0, -196, 0, 0));
        assertFalse(StormStructureController.withinTrialObservation(196.001, 0, 0, 0));
        assertFalse(StormStructureController.trialMovedAway(160, 0));
        assertTrue(StormStructureController.trialMovedAway(160.001, 0));
    }

    @Test void geodeInfoAndCylinderOcclusionFollowUpperFirstGeometry() {
        var shape = new it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap();
        shape.put(BlockPos.asLong(0, 10, 0), (byte) 2);
        shape.put(BlockPos.asLong(4, 20, 0), (byte) 3);
        var candidate = new StormGeodeSeed.Candidate(BlockPos.ZERO, new Vec3(0.5, 12.5, 0.5), shape,
                new int[]{0, 1, 1, 1}, it.unimi.dsi.fastutil.longs.LongSet.of());
        var info = StormStructureController.geodeInfo(candidate);
        assertEquals(20, info.topY());
        assertEquals(4.0, info.extent(), 1e-9);
        var cells = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        cells.add(BlockPos.asLong(1, 15, 0));
        assertTrue(StormStructureController.cellsInCylinder(cells, 0.5, 0.5, 5, 12));
        assertFalse(StormStructureController.cellsInCylinder(cells, 0.5, 0.5, 5, 16));
        assertFalse(StormStructureController.cellsInCylinder(cells, 20.5, 0.5, 5, 12));
    }

    @Test void digPersistsAbsorbedCellsAndComparesByContent() {
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var data = new StormStructureData();
        var plain = new StormStructureData.Dig(3, 42, 100);
        var absorbed = new StormStructureData.Dig(3, 42, 100, new long[]{11L, 22L});
        assertNotEquals(plain, absorbed);
        assertEquals(absorbed, new StormStructureData.Dig(3, 42, 100, new long[]{11L, 22L}));
        assertEquals(absorbed.hashCode(), new StormStructureData.Dig(3, 42, 100, new long[]{11L, 22L}).hashCode());
        data.trial(dimension, absorbed);
        var restored = StormStructureData.load(data.save(new CompoundTag(), null), null);
        assertEquals(absorbed, restored.trials.get(dimension));
        assertArrayEquals(new long[]{11L, 22L}, restored.trials.get(dimension).absorbed());
    }
}
