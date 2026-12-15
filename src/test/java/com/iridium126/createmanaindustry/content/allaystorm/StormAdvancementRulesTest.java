package com.iridium126.createmanaindustry.content.allaystorm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.iridium126.createmanaindustry.infrastructure.advancement.ReturnMindMilestones;
import org.junit.jupiter.api.Test;

class StormAdvancementRulesTest {

    @Test
    void geodeKillRequiresAboveHalfHealthBeforeFatalBlast() {
        assertTrue(StormBlast.isHighHealthGeodeKill(11.0f, 20.0f, true, false));
        assertFalse(StormBlast.isHighHealthGeodeKill(10.0f, 20.0f, true, false));
        assertFalse(StormBlast.isHighHealthGeodeKill(20.0f, 20.0f, true, true));
        assertFalse(StormBlast.isHighHealthGeodeKill(15.0f, 20.0f, false, false));
    }

    @Test
    void lastSafeMarginOnlyAwardsWhenTheCastEndsOneSuccessBelowThreshold() {
        assertTrue(ReturnMindMilestones.isLastSafeMargin(63, false, 64));
        assertFalse(ReturnMindMilestones.isLastSafeMargin(64, true, 64));
        assertFalse(ReturnMindMilestones.isLastSafeMargin(63, true, 64));
        assertFalse(ReturnMindMilestones.isLastSafeMargin(64, false, 64));
        assertFalse(ReturnMindMilestones.isLastSafeMargin(62, false, 64));
        assertFalse(ReturnMindMilestones.isLastSafeMargin(0, false, 1));
    }
}
