package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IterationRpFrameRoutesTest {
    @Test
    void rayAndShadowOwnershipIsIndependentOfRadianceReconstruction() {
        var session = ShaderPackSession.candidate(ShaderPackInventory.of(Map.of()));
        for (int mask = 0; mask < 8; mask++) {
            boolean dxr = (mask & 1) != 0, rr = (mask & 2) != 0, nrd = (mask & 4) != 0;
            session.beginIterationRpRtxFrame();
            session.selectIterationRpRoutes(dxr, rr, nrd, nrd, nrd);
            assertEquals(dxr, session.dxrFrame());
            assertEquals(rr, session.rrFrame());
            assertEquals(nrd, session.sigmaFrame());
            assertEquals(nrd && !rr, session.nrdFrame(0));
            assertEquals(nrd && !rr, session.nrdFrame(1));
        }
    }

    @Test
    void discardedFrameResetsReconstructionAndEachNativeSignalOnFirstUse() {
        var session = ShaderPackSession.candidate(ShaderPackInventory.of(Map.of()));
        session.selectIterationRpRoutes(true, true, true, true, true);
        session.worldFrameDiscarded();
        assertTrue(session.rrFrame());
        assertTrue(session.dxrFrame());
        session.beginIterationRpRtxFrame();
        session.selectIterationRpRoutes(true, false, true, false, true);
        assertTrue(session.dxrFrame());
        assertTrue(session.sigmaFrame());
        assertTrue(session.nrdFrame(0));
        assertFalse(session.nrdFrame(1));
        assertTrue(session.finishIterationRpResolve(false, false));
        assertTrue(session.takeNativeFilterReset(1));
        assertFalse(session.takeNativeFilterReset(1));
        assertTrue(session.takeNativeFilterReset(0));
        assertFalse(session.finishIterationRpResolve(false, false));
    }
}
