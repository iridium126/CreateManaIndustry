package com.iridium126.createmanaindustry.content.allaystorm;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

class StormSphereAttackTest {
    @Test void launchPreviewMatchesEveryCraftedPlotCell() {
        var grid = com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels.preview();
        int occupied = 0;
        for (int z = 0; z < grid.depth; z++) for (int y = 0; y < grid.height; y++)
            for (int x = 0; x < grid.width; x++) if (grid.solid(x, y, z)) occupied++;
        assertEquals(StormSphere.CELLS.size(), occupied);
        for (var p : StormSphere.CELLS) assertTrue(grid.solid(p.getX()+4, p.getY()+4, p.getZ()+4));
    }

    @Test void fallbackHasItsOwnClockAndDoubleTheDefaultInterval() {
        var kind = StormAttackKind.SPHERE;
        assertEquals(2 * StormAttackKind.GEODE.minIntervalSeconds(), kind.minIntervalSeconds());
        assertEquals(2 * StormAttackKind.GEODE.maxIntervalSeconds(), kind.maxIntervalSeconds());
        var draw = new StormAttackDraw();
        var stats = new StormAttackStats();
        var player = UUID.randomUUID();
        var players = List.of(player);
        assertTrue(draw.due(kind, players, p -> p, 0, () -> 0, stats).isEmpty());
        assertTrue(draw.due(StormAttackKind.GEODE, players, p -> p, 0, () -> 0, stats).isEmpty());
        assertEquals(players, draw.due(StormAttackKind.GEODE, players, p -> p, 600, () -> 0, stats));
        assertFalse(draw.anyDue(kind,players,p -> p,1199));
        assertEquals(players,draw.due(kind,players,p -> p,1200,() -> 0,stats));
    }

    @Test void gatherWindowAccountsForAltitudeAndPopulation() {
        int duration = StormSphereAttack.duration(55,48);
        assertTrue(duration > StormSphereAttack.duration(11,4));
        assertTrue(duration < StormSphereAttack.duration(79,48));
        assertEquals(186, StormGatherRules.required(186,0,duration));
        assertEquals(168, StormGatherRules.required(186,duration,duration));
    }

    @Test void neighbouringContactsConfirmOneRidgeButNotADistantOne() {
        var chase = new StormChase();
        var a = new BlockPos(-7,90,4);
        for (int i=0; i<23; i++) chase.evidence(i%2 == 0 ? a : a.east(4).above(5));
        assertNull(chase.mountain());
        chase.evidence(a);
        assertEquals(a,chase.mountain());
        chase.evidence(a.north(24));
        assertNull(chase.mountain());
        chase.evidence(null);
        assertNull(chase.mountain());
    }

    @Test void mountainCoverageDiscountsAirAndProtectedCells() {
        var field = StormBlastCoverage.ground(StormGeodeSeed.power(257));
        var origin = BlockPos.ZERO;
        StormBlastCoverage.Material rock = pos -> 6;
        int full = field.score(origin,rock,100);
        int edge = field.score(origin,p -> p.getX() < 0 ? -1 : 6,100);
        assertTrue(full > edge && edge > 0);
        assertEquals(0,field.score(origin,p -> 100,100));
    }

    @Test void mountainsPreferTheSameVolumeAboveTheClearanceFloor() {
        var field = StormBlastCoverage.ground(StormGeodeSeed.power(257));
        int low = field.score(BlockPos.ZERO, p -> 6,30);
        int high = field.score(BlockPos.ZERO.above(60),p -> 6,30);
        assertTrue(low > 0);
        assertEquals(3 * low,high);
    }
}
