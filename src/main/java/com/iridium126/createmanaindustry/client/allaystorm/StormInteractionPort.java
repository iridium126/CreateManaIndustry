package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets;

/** Interaction queue reset and member status/motion overrides. */
public interface StormInteractionPort {
    void resetStormInteractions();
    void queueStormTraits(StormInteractionPackets.Status status);
    void queueStormMotion(StormInteractionPackets.Motion motion);
}
