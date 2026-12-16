package com.iridium126.createmanaindustry.content.allaystorm;

import static org.junit.jupiter.api.Assertions.*;
import java.util.HashSet;
import java.util.function.IntBinaryOperator;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class StormChaseTest {
    private static final Vec3 START = new Vec3(.5, 128, .5), FAR = START.add(10_000, 0, 0);
    private final WorldBorder border = new WorldBorder();
    private final StormChase chase = new StormChase();

    @Test void isolatedPillarDoesNotStopTheBodyButBroadGroundDoes() {
        IntBinaryOperator pillar = (x, z) -> Math.abs(x) <= 1 && Math.abs(z) <= 1 ? 200 : 64;
        Vec3 next = chase.pursue(START, FAR, 4, 0,
                (x, z) -> StormTerrainHeight.representative(x, z, pillar), border, -64);
        assertEquals(.1, next.x - START.x, 1e-8);
        // A committed direct route must not keep its own live clearance across ticks.
        assertEquals(next, chase.pursue(next, FAR, 4, 1, (x, z) -> 121, border, -64));
        assertEquals(next, chase.pursue(next, FAR, 4, 2, (x, z) -> StormTerrainHeight.UNKNOWN, border, -64));
        assertTrue(chase.pursue(next, FAR, 4, 3, (x, z) -> 120, border, -64).x > next.x);
    }

    @Test void distantAndColdTilesAreReadOncePerTickIncludingNegativeCoordinates() {
        var seen = new HashSet<Long>();
        Vec3 from = new Vec3(-5000.5, 128, -90.5);
        Vec3 next = chase.pursue(from, FAR, 69, 0, (x, z) -> {
            assertTrue(seen.add(ChunkPos.asLong(x, z)));
            assertTrue(x < from.x + 220 && x >= from.x - 96);
            return x >= from.x + 84 ? StormTerrainHeight.UNKNOWN : 64;
        }, border, -64);
        assertTrue(next.x > from.x, "cold horizon stalled an open local step");
        assertFalse(seen.isEmpty());
        assertTrue(seen.size() <= StormChase.PLAN_TILES + 225);
    }

    @Test void farTargetMovingAlongItsBearingDoesNotRepeatTheLongSweep() {
        int[] calls = {0};
        IntBinaryOperator flat = (x, z) -> { calls[0]++; return 64; };
        Vec3 next = chase.pursue(START, FAR, 69, 0, flat, border, -64);
        int sweep = calls[0];
        assertTrue(sweep <= StormChase.PLAN_TILES);
        calls[0] = 0;
        assertTrue(chase.pursue(next, FAR.add(80, 0, 0), 69, 8, flat, border, -64).x > next.x);
        assertTrue(calls[0] > 0 && calls[0] <= 225 && calls[0] < sweep);
    }

    @Test void movingGoalBeyondABroadMountainKeepsTheDetourAcrossSlices() {
        Vec3 center = START;
        int[] calls = {0};
        IntBinaryOperator mountain = (x, z) -> {
            calls[0]++;
            return x >= 112 && x <= 156 && Math.abs(z) <= 24 ? 180 : 64;
        };
        for (int tick = 0; tick < 4000 && center.x < 220; tick++) {
            calls[0] = 0;
            Vec3 next = chase.pursue(center, FAR.add(tick, 0, tick), 69, tick, mountain, border, -64);
            assertTrue(calls[0] <= StormChase.PLAN_TILES + 225);
            assertEquals(START.y, next.y);
            assertTrue(next.distanceTo(center) <= .100001);
            if (next.x >= 112 && next.x <= 156) assertTrue(Math.abs(next.z) > 90);
            center = next;
        }
        assertTrue(center.x >= 220, "never passed the mountain covering the look point");
    }

    @Test void aReplacementRouteDoesNotTurnBackToItsOldOrigin() {
        Vec3 center = START;
        for (int tick = 0; tick < 8; tick++)
            center = chase.pursue(center, FAR, 22, tick, (x, z) -> 64, border, -64);
        IntBinaryOperator mountain = (x, z) -> x >= 80 && x <= 148 && Math.abs(z) <= 85 ? 200 : 64;
        for (int tick = 8; tick < 160; tick++) {
            Vec3 next = chase.pursue(center, FAR.add(0, 0, 400), 22, tick, mountain, border, -64);
            assertTrue(next.x >= center.x - 1e-8, "returned to an obsolete search origin");
            center = next;
        }
        assertTrue(center.x > 5 && Math.abs(center.z - START.z) > 1);
    }

    @Test void budgetDefersWithoutLosingTheFrontierOrCachingTheMiss() {
        var search = new StormChase.Search(START, FAR, START.add(128, 0, 0), 4);
        assertFalse(search.advance((x, z) -> x > START.x ? StormChase.DEFERRED : StormChase.OPEN));
        assertEquals(0, search.expanded);
        var visited = new HashSet<Vec3>();
        boolean complete = false;
        for (int tick = 0; tick < 40 && !complete; tick++) {
            int before = visited.size();
            complete = search.advance((x, z) -> {
                assertTrue(visited.add(new Vec3(x, 128, z)), "duplicate grid probe");
                return StormChase.OPEN;
            });
            assertTrue(visited.size() - before <= StormChase.PROBES);
        }
        assertTrue(complete);
        assertTrue(search.route().getLast().x >= START.x + 124);
    }

    @Test void permanentlyMissingNeighborDoesNotBlockAKnownAlternative() {
        Vec3 goal = START.add(40, 0, 0);
        var search = new StormChase.Search(START, goal, goal, 2);
        StormChase.Clearance gap = (x, z) -> x >= 4 && x <= 12 && Math.abs(z) <= 4
                ? StormChase.UNKNOWN : StormChase.OPEN;
        boolean complete = false;
        for (int tick = 0; tick < 16 && !complete; tick++) complete = search.advance(gap);
        assertTrue(complete);
        var route = search.route();
        assertTrue(route.getLast().distanceTo(goal) <= 4);
        assertTrue(route.stream().allMatch(p -> gap.at(p.x, p.z) == StormChase.OPEN));
        assertTrue(route.stream().anyMatch(p -> Math.abs(p.z) > 4));
    }

    @Test void borderAndBuildFloorAreHardConstraintsEvenWhenTerrainIsOpen() {
        border.setSize(8);
        assertEquals(START, chase.pursue(START, FAR, 2, 0, (x, z) -> 64, border, -64));
        border.setSize(10_000);
        assertEquals(START, chase.pursue(START, FAR, 2, 8, (x, z) -> 64, border, 121));
    }
}
