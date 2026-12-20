package com.iridium126.createmanaindustry.content.allaystorm;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StormMemberRegistryTest {
    @Test void warehouseAndSphereHaveIndependentLifetimes() {
        var registry = new StormMemberRegistry();
        registry.hold(7);
        registry.seat(12, 7);
        registry.drop(7);
        assertTrue(registry.get(7));
        registry.hold(7);
        assertTrue(registry.release(12, 7));
        assertTrue(registry.get(7));
        registry.drop(7);
        assertFalse(registry.get(7));
    }

    @Test void staleOwnerCannotReleaseNewClaim() {
        var registry = new StormMemberRegistry();
        registry.claim(1, 131071);
        assertTrue(registry.release(1, 131071));
        registry.claim(2, 131071);
        assertFalse(registry.release(1, 131071));
        assertTrue(registry.get(131071));
        registry.clear();
        assertTrue(registry.mask().isEmpty());
    }
}
