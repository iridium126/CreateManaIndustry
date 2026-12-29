package com.iridium126.createmanaindustry.client.xessfg;

import java.io.BufferedWriter;
import java.io.StringWriter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class XessFgFrameStatsTest {
    @Test
    void cameraSamplesKeepOrdinalAndRejectOtherSessionsAndPresentIds() throws Exception {
        try (var profile = new XessFgFrameStats()) {
            profile.beginFrame(101, 0);
            XessFgFrameStats.current().sessionId = 3;
            XessFgFrameStats.current().presentId = 17;
            profile.endFrame();
            var records = java.nio.LongBuffer.wrap(new long[]{
                    101, 18, 1, 20, 10, 7, 15, 14, 500, 0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,
                    101, 17, 0, 20, 10, 7, 15, -12, 0, 0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,
                    101, 17, 3, 30, 10, 7, 25, 24, 600, -3000000,-2000000,0,0,1,1000000,30000,10000,20000,120000,300000,666667,2500000,1500000,70000,1000000,200000,50000,80000,3481600});
            profile.recordFlips(3, records, 3);
            profile.recordFlips(4, java.nio.LongBuffer.wrap(new long[]{101, 17, 3, 40, 10, 7, 35, 34, 700, 0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0}), 1);
            var text = new StringWriter();
            try (var out = new BufferedWriter(text)) { profile.write(out); }
            var lines = text.toString().lines().toList();
            var columns = java.util.List.of(lines.getFirst().split(",", -1));
            var values = lines.get(1).split(",", -1);
            assertEquals(columns.size(), values.length);
            assertEquals("", values[columns.indexOf("flip_2_qpc")]);
            assertEquals("30", values[columns.indexOf("flip_4_qpc")]);
            assertEquals("stationary", values[columns.indexOf("warp_1_reason")]);
            assertEquals("-1", values[columns.indexOf("warp_mouse_1_qpc")]);
            assertEquals("warped", values[columns.indexOf("warp_4_reason")]);
            assertEquals("-3.0", values[columns.indexOf("warp_4_requested_yaw_deg")]);
            assertEquals("0.02", values[columns.indexOf("warp_4_fallback_ratio")]);
            assertEquals("", values[columns.indexOf("warp_1_clamped")]);
            assertEquals("0.666667", values[columns.indexOf("warp_4_compensation_ratio")]);
            assertEquals("2.5", values[columns.indexOf("warp_4_pose_jump_deg")]);
            assertEquals("1.5", values[columns.indexOf("warp_4_ready_wait_ms")]);
            assertEquals("0.07", values[columns.indexOf("warp_4_sample_to_submit_ms")]);
            assertEquals("1.0", values[columns.indexOf("warp_4_pose_only")]);
            assertEquals("3481600", values[columns.indexOf("warp_4_guard_base_bytes")]);
            assertEquals("600", values[columns.indexOf("warp_4_gpu_ns")]);
        }
    }

    @Test
    void mapsEachQueueInItsOwnClockDomainAndPreservesMissingSamples() {
        var clock = new XessFgClockTimeline();
        long missing = XessFgFrameStats.UNAVAILABLE;
        clock.add(new long[]{10, 500, 100, 100, 1000, 110, 200, 50, 100, 50});
        clock.add(new long[]{10, 700, 122, 100, 1400, 130, 200, 150, 120, 50});
        assertEquals(111, clock.toQpc(600, XessFgClockTimeline.ARC_COPY));
        assertEquals(120, clock.toQpc(1200, XessFgClockTimeline.ARC_PREPARE));
        assertEquals(115, clock.toQpc(125, XessFgClockTimeline.RTX_COPY));
        assertEquals(95, clock.toQpc(450, XessFgClockTimeline.ARC_COPY));
        assertEquals(135, clock.toQpc(1500, XessFgClockTimeline.ARC_PREPARE));
        assertEquals(missing, clock.toQpc(missing, XessFgClockTimeline.ARC_PREPARE));

        var local = new XessFgClockTimeline();
        local.add(new long[]{10, missing, missing, missing, 1000, 110, 200, missing, missing, missing});
        assertEquals(missing, local.toQpc(600, XessFgClockTimeline.ARC_COPY));
    }

    @Test
    void alignsElapsedIntervalWithPrecedingFrameAndLeavesUnavailableMetricsEmpty() throws Exception {
        var profile = new XessFgFrameStats();
        assertNull(XessFgFrameStats.current());
        try (profile) {
            profile.beginFrame(101, 25_000_000);
            XessFgFrameStats.current().route = "opengl";
            profile.endFrame();
            assertNull(XessFgFrameStats.current());

            profile.beginFrame(102, 41_000_000);
            XessFgFrameStats.current().route = "dxgi";
            XessFgFrameStats.current().slotsInUse = 4;
            profile.endFrame();

            var text = new StringWriter();
            try (var writer = new BufferedWriter(text)) {
                profile.write(writer);
            }
            var lines = text.toString().lines().toList();
            var columns = java.util.List.of(lines.getFirst().split(",", -1));
            var first = lines.get(1).split(",", -1);
            var second = lines.get(2).split(",", -1);
            assertEquals(columns.size(), first.length);
            assertEquals(columns.size(), second.length);
            assertEquals("41000000", first[columns.indexOf("next_tick_interval_ns")]);
            assertEquals("", second[columns.indexOf("next_tick_interval_ns")]);
            assertEquals("4", second[columns.indexOf("slots_in_use")]);
            assertEquals("", second[columns.indexOf("sdk_frame_result")]);
            assertEquals("", second[columns.indexOf("arc_texture_upload_gpu_ns")]);
        }
    }
}
