package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.Arrays;
import java.util.BitSet;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormNearbyRosterTest {
    @Test void translatedIndexMatchesFreshDrawsIncludingLifeChangesAndReturns() {
        var data = AllayStormData.create(BlockPos.ZERO, 8192, 0, 1234);
        var index = new StormNearbyRoster();
        var reserved = new BitSet();
        var returns = new StormMemberReturns();
        var random = new java.util.Random(8192);
        for (int frame = 0; frame < 80; frame++) {
            long tick = 10000L + frame + (frame >= 40 ? 100000 : 0);
            var center = new Vec3(-100 + frame * 1.25, 120 + Math.sin(frame), 300 - frame);
            if (frame == 25) data.count += 32;
            if (frame == 55) data.stormSeed++;
            data.dead.flip(0, 150);
            reserved.flip(350, 800);
            var slots = new Vec3[12];
            for (int rank = 0; rank < slots.length; rank++)
                slots[rank] = center.add(random.nextDouble(-40,40), random.nextDouble(-8,8), random.nextDouble(-40,40));
            var expected = new StormNearbyRoster(data, center, tick, reserved, returns, tick).match(slots, frame);
            var actual = index.refresh(data, center, tick, reserved, returns, tick).match(slots, frame);
            assertArrayEquals(expected.members(), actual.members(), "frame " + frame);
            assertEquals(expected.farthest(), actual.farthest());
            for (int id : actual.members()) returns.released(id, tick, slots[0], 2);
        }
    }

    @Test void ringAndStarfallShareNearestEligibleMembers() {
        var center = new Vec3(10, 128, -5);
        var data = AllayStormData.create(BlockPos.containing(center), 12000, 0, 1234);
        var reserved = new BitSet();
        data.dead.set(0, 13);
        reserved.set(13, 45);
        var nearby = new StormNearbyRoster(data, center, 1000, reserved);
        var ring = new Vec3[StormRingGeometry.MEMBERS];
        var axis = new Vec3(1, 0, 0);
        var right = StormRingGeometry.right(axis, Vec3.ZERO);
        for (int i = 0; i < ring.length; i++) ring[i] = center.add(0, -4, 0)
                .add(StormRingGeometry.offset(axis, right, i, 0));
        var ringMatch = nearby.match(ring, 17);
        assertArrayEquals(ringMatch.members(), nearby.match(ring, 17).members());
        assertEquals(ring.length, Arrays.stream(ringMatch.members()).distinct().count());
        for (int member : ringMatch.members()) {
            assertTrue(member >= 45);
            reserved.set(member);
        }

        var column = new Vec3[StarfallColumnRules.MEMBERS];
        for (int i = 0; i < column.length; i++) column[i] = StarfallColumnRules.gather(center.add(8, -8, 0), i, 17);
        var columnMatch = nearby.match(column, 17);
        assertEquals(column.length, Arrays.stream(columnMatch.members()).distinct().count());
        for (int member : columnMatch.members()) assertFalse(reserved.get(member) || data.dead.get(member));

        float radius = AllayStormData.vortexRadius(data.count);
        var phase = AllayStormPhases.evaluate(data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                data.createdAtGameTime, 1000, data.count, data.stormSeed);
        assertFasterThanRandom(data, phase, center, radius, column, reserved, columnMatch);
        var empty = new BitSet();
        assertFasterThanRandom(data, phase, center, radius, ring, empty, ringMatch);
        assertTrue(StormNearbyRoster.gatherSeconds(columnMatch.farthest(), 5)
                < Math.max(4, (radius * 2 + 16) * 2 / StormAttackMembers.SPEED));
    }

    private static void assertFasterThanRandom(AllayStormData data, AllayStormPhases phase, Vec3 center,
                                                float radius, Vec3[] slots, BitSet reserved, StormNearbyRoster.Match match) {
        int[] random = StormAttackMembers.selectExact(data.count, data.dead, reserved, slots.length, 17);
        double farthest = 0;
        for (int i = 0; i < slots.length; i++) {
            var home = StormNearbyRoster.home(StormMemberHash.memberSeed(data.stormSeed, random[i]), radius, phase, center);
            farthest = Math.max(farthest, home.distanceTo(slots[i]));
        }
        assertTrue(match.farthest() < farthest);
    }

    @Test void returningMembersYieldToCleanNeighbours() {
        var center = new Vec3(0, 128, 0);
        var data = AllayStormData.create(BlockPos.containing(center), 16, 0, 1234);
        var reserved = new BitSet();
        float radius = AllayStormData.vortexRadius(data.count);
        var phase = AllayStormPhases.evaluate(data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                data.createdAtGameTime, 1000, data.count, data.stormSeed);
        var home = StormNearbyRoster.home(StormMemberHash.memberSeed(data.stormSeed, 0), radius, phase, center);
        var slots = new Vec3[]{home};
        assertEquals(0, new StormNearbyRoster(data, center, 1000, reserved).match(slots, 7).members()[0]);
        var returns = new StormMemberReturns();
        returns.released(0, 1000, home.add(500, 0, 0), 0);
        int picked = new StormNearbyRoster(data, center, 1000, reserved, returns, 1000).match(slots, 7).members()[0];
        assertNotEquals(0, picked);
    }

    @Test void growthBornMembersYieldToSettledNeighbours() {
        var center = new Vec3(0, 128, 0);
        var data = AllayStormData.create(BlockPos.containing(center), 16, 0, 1234);
        var reserved = new BitSet();
        float radius = AllayStormData.vortexRadius(data.count);
        var phase = AllayStormPhases.evaluate(data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                data.createdAtGameTime, 1000, data.count, data.stormSeed);
        var home = StormNearbyRoster.home(StormMemberHash.memberSeed(data.stormSeed, 0), radius, phase, center);
        var slots = new Vec3[]{home};
        assertEquals(0, new StormNearbyRoster(data, center, 1000, reserved).match(slots, 7).members()[0]);
        var returns = new StormMemberReturns();
        returns.released(0, 1000, StormBirthRules.ring(0, radius, center), StormBirthRules.MARGIN);
        int picked = new StormNearbyRoster(data, center, 1000, reserved, returns, 1000).match(slots, 7).members()[0];
        assertNotEquals(0, picked);
    }

    @Test void birthRingMatchesTheShaderContract() {
        var center = new Vec3(10, 128, -5);
        assertEquals(new Vec3(132, 128, -5), StormBirthRules.ring(0, 2, center));
        double angle = 2.399963, reach = 122;
        assertEquals(new Vec3(10 + Math.cos(angle) * reach, 128, -5 + Math.sin(angle) * reach),
                StormBirthRules.ring(1, 2, center));
        assertEquals(120 + AllayStormData.RADIUS_MAX, StormBirthRules.maxReach());
        assertTrue(StormMemberReturns.CAP >= StormBirthRules.maxReach() + StormBirthRules.MARGIN);
    }

    @Test void reuseTracksSeedGrowthDeathsAndMovingNegativeCells() {
        var cached = new StormNearbyRoster();
        var reserved = new BitSet();
        var returns = new StormMemberReturns();
        returns.released(43, 990, Vec3.ZERO, 4);
        for (int seed : new int[]{12, 18}) {
            var data = AllayStormData.create(BlockPos.ZERO, 4096, 0, seed);
            for (int size : new int[]{64, 512, 4096, 128}) {
                data.count = size;
                data.dead.set(0, 9);
                reserved.flip(11, 26);
                var center = new Vec3(-size - .25, 128, size + .625);
                var slots = new Vec3[]{center, center.add(32, -12, 16), center.add(-4, 5, -12)};
                var fresh = new StormNearbyRoster(data, center, 1000, reserved, returns, 996);
                cached.refresh(data, center, 1000, reserved, returns, 996);
                for (int draw : new int[]{1, 2}) {
                    var expected = fresh.match(slots, draw);
                    var actual = cached.match(slots, draw);
                    assertArrayEquals(expected.members(), actual.members());
                    assertEquals(expected.farthest(), actual.farthest());
                }
            }
        }
    }

    @Test void exhaustedReservationsDoNotReturnPartialRosters() {
        var data = AllayStormData.create(BlockPos.ZERO, 16, 0, 1);
        var reserved = new BitSet();
        reserved.set(4, 16);
        var slots = new Vec3[5];
        Arrays.fill(slots, Vec3.ZERO);
        assertEquals(0, new StormNearbyRoster(data, Vec3.ZERO, 10, reserved).match(slots, 9).members().length);
    }
}
