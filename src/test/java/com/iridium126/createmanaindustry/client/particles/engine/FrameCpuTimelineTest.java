package com.iridium126.createmanaindustry.client.particles.engine;

import static com.iridium126.createmanaindustry.client.particles.engine.FrameCpuTimeline.Phase.*;
import static org.junit.jupiter.api.Assertions.*;
import java.io.StringWriter;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class FrameCpuTimelineTest {
    @Test void exclusiveTimesIncludeRepeatedTicksAndOnlyOuterWorld() throws Exception {
        var t = new FrameCpuTimeline();
        t.begin(0, 100, 102);
        t.mark(TICK, 105);
        t.mark(TICK_LOOP, 110);
        t.mark(TICK, 111);
        t.mark(GAME_PRE, 120);
        t.world(true, 122);
        t.world(true, 123);
        t.world(false, 125);
        t.world(false, 140);
        t.mark(DISPLAY, 145);
        t.mark(BETWEEN, 156);
        t.nextHead(160);
        t.nextHead(180);
        var out = new StringWriter();
        t.write(out, new long[]{7}, new long[]{8}, 1);
        var row = out.toString().split("\n")[1].split(",");
        assertArrayEquals(new String[]{"7","8","2","60"}, Arrays.copyOf(row,4));
        assertEquals("14",row[4 + TICK.ordinal()]);
        assertEquals("18",row[4 + WORLD.ordinal()]);
        assertEquals("5",row[4 + GAME_POST.ordinal()]);
        assertEquals("4",row[4 + BETWEEN.ordinal()]);
        assertEquals(60,Arrays.stream(row).skip(4).mapToLong(Long::parseLong).sum());
    }

    @Test void missingNextHeadIsUnknownEvenAtBlockBoundary() throws Exception {
        var t = new FrameCpuTimeline();
        for(int i=0;i<=256;i++) {
            t.nextHead(10L*i);
            t.begin(i,10L*i,10L*i+1);
            t.mark(BETWEEN,10L*i+9);
        }
        var out = new StringWriter();
        t.write(out,new long[257],new long[257],257);
        var rows = out.toString().split("\n");
        assertTrue(rows[256].startsWith("0,0,0,10,"));
        assertTrue(rows[257].startsWith("0,0,0,NaN,"));
        assertTrue(rows[257].endsWith(",NaN"));
    }
}
