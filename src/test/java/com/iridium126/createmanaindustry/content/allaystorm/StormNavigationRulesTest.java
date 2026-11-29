package com.iridium126.createmanaindustry.content.allaystorm;

import static org.junit.jupiter.api.Assertions.*;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class StormNavigationRulesTest {
    @Test void mediaWinsThenExistingTargetAndRange() {
        UUID far = new UUID(0, 1), near = new UUID(0, 2);
        assertTrue(StormChase.better(11, far, 300, 10, near, 1, near));
        assertTrue(StormChase.better(10, far, 300, 10, near, 1, far));
        assertTrue(StormChase.better(0, near, 1, 0, far, 300, far));
        assertTrue(StormChase.better(10, far, 1, 10, near, 1, null));
    }

    @Test void fixedHeightSearchFindsAWayAroundTheRidge() {
        Vec3 from = new Vec3(0,128,0), to = new Vec3(40,128,0);
        var search = new StormChase.Search(from,to,to,2);
        StormChase.Clearance terrain = (x,z) -> x >= 12 && x <= 24 && Math.abs(z) < 12
                ? StormChase.BLOCKED : StormChase.OPEN;
        for (int slice = 0; slice < 16 && !search.advance(terrain); slice++) {}
        var route = search.route();
        assertFalse(route.isEmpty());
        assertTrue(route.stream().anyMatch(point -> Math.abs(point.z) >= 12));
        assertTrue(route.getLast().distanceTo(to) <= 4);
        assertTrue(route.stream().allMatch(point -> point.y == from.y));
    }

    @Test void drillStationsOfferBothInclinationsAndBackgroundUsesTheConfirmedClock() {
        Vec3 block = Vec3.atCenterOf(BlockPos.ZERO);
        var drill = new StormRingDrill(1,BlockPos.ZERO,block.add(0,4,0),16,()->true,p->true,result->{});
        var stations = drill.stations(block);
        assertTrue(stations.stream().anyMatch(s -> Math.abs(s.stop().subtract(block).normalize().y - Math.cos(Math.PI/12)) < 1e-6));
        assertTrue(stations.stream().anyMatch(s -> Math.abs(s.stop().subtract(block).normalize().y - Math.cos(Math.PI/6)) < 1e-6));
        assertEquals(150,StormRings.logicalFlightTicks(Vec3.ZERO,new Vec3(0,30,0)));
    }
}
