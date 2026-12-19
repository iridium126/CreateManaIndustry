package com.iridium126.createmanaindustry.content.allaystorm;

import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;

/** Transient generation override, never inherited by a moved or copied crank. */
public interface StormCrank {
    void cmi$drive(int rpm, float capacity);

    static void drive(HandCrankBlockEntity crank, int rpm) {
        drive(crank,rpm,0);
    }

    static void drive(HandCrankBlockEntity crank, int rpm, float capacity) {
        ((StormCrank) crank).cmi$drive(rpm,rpm==0 ? 0 : capacity);
    }
}
