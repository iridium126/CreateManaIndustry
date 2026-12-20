package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.Section;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormTerrainCoverageTest {
    @Test void independentCorridorsKeepSharedSectionsAndClipHeight() {
        var coverage = new StormTerrainCoverage();
        for (int i = 0; i < 2; i++) {
            coverage.begin(-1, 1);
            coverage.include(-64, -64, 0, 0, 64, 0);
            coverage.include(0, -64, 0, 0, 64, 64);
            assertEquals(i == 0, coverage.finish());
            assertEquals(27, coverage.sections().size());
            assertFalse(coverage.sections().contains(new Section(-3, 0, 3)));
            assertTrue(coverage.movingBounds().contains(-48, 0, 48));
        }
        coverage.begin(-1, 1);
        coverage.include(-32, -64, 0, 0, 64, 0);
        assertTrue(coverage.finish());
        assertEquals(9, coverage.sections().size());
        assertTrue(coverage.sections().contains(new Section(0, 0, 0)));
        coverage.begin(-1, 1);
        assertTrue(coverage.finish());
        assertTrue(coverage.sections().isEmpty());
    }
}
