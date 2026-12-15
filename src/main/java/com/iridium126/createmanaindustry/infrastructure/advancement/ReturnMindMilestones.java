package com.iridium126.createmanaindustry.infrastructure.advancement;

/** Pure milestone predicates for Returning the Mind progressions. */
public final class ReturnMindMilestones {

    private ReturnMindMilestones() {}

    /**
     * The last safe margin requires the whole cast to end at exactly
     * {@code threshold - 1} successful casts without ever reaching the
     * summoning threshold.
     */
    public static boolean isLastSafeMargin(int batchCount, boolean thresholdReached, int threshold) {
        return !thresholdReached && threshold > 1 && batchCount == threshold - 1;
    }
}
