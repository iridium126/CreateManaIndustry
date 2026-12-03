package com.iridium126.createmanaindustry.client.allaystorm;

import net.minecraft.world.phys.Vec3;

/** Server feedback snapshots and GPU capture passes. */
public interface StormFeedbackPort {
    void correction(int member, float x, float y, float z, float arrival,
                    float vx, float vy, float vz, float strength);
    boolean capturePositions(int counterSlot, Vec3 anchor, int players);
    boolean captureWaveContacts(int counterSlot, int localMask, Vec3 aim, Vec3 previous, float time, float dt,
                                StormWaveContactTarget state);
}
