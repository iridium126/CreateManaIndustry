package com.iridium126.createmanaindustry.content.allaystorm;

import com.simibubi.create.content.kinetics.crank.HandCrankBlockEntity;

/** Transient generation override, never inherited by a moved or copied crank. */
public interface StormCrank {
    void cmi$drive(int rpm);

    static void drive(HandCrankBlockEntity crank, int rpm) {
        ((StormCrank) crank).cmi$drive(rpm);
    }
}
