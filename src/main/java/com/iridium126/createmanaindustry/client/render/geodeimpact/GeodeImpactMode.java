package com.iridium126.createmanaindustry.client.render.geodeimpact;

/** Land impacts burn; water impacts quench into steam. */
public enum GeodeImpactMode {
    LAND, STEAM;

    public static GeodeImpactMode of(boolean water) {
        return water ? STEAM : LAND;
    }
}
