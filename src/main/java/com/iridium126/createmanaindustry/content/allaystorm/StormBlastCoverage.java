package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.ArrayList;
import net.minecraft.core.BlockPos;

/** Estimate mountain blast coverage without rolling noise, issuing events or reading live chunks on workers. */
final class StormBlastCoverage {
    private record Sample(int x, int y, int z, double q) {}
    private final Sample[] samples;
    static StormBlastCoverage ground(float power) {
        var profile = GeodeImpactProfile.of(GeodeImpactProfile.STANDARD_RADIUS, power, false,
                com.iridium126.createmanaindustry.infrastructure.config.ServerConfig.stormGeodeCraterRadius);
        return new StormBlastCoverage(profile.crater(), 2);
    }

    private StormBlastCoverage(double radius, int step) {
        var offsets = new ArrayList<Sample>();
        int extent = (int)(radius / step) * step;
        for (int y = -extent; y <= extent; y += step) {
            for (int z = -extent; z <= extent; z += step) for (int x = -extent; x <= extent; x += step) {
                double q = (x*x + y*y + z*z) / (radius*radius);
                if (q <= 1) offsets.add(new Sample(x,y,z,q));
            }
        }
        samples = offsets.toArray(Sample[]::new);
    }

    // Negative resistance denotes an excluded cell.
    interface Material { float resistance(BlockPos pos); }

    int score(BlockPos center, Material terrain, double floor) {
        var p = new BlockPos.MutableBlockPos();
        int gain = 0;
        for (var offset : samples) {
            p.setWithOffset(center, offset.x, offset.y, offset.z);
            float resistance = terrain.resistance(p);
            if (resistance < 0 || resistance >= BlastShape.RESISTANCE_CUTOFF) continue;
            double yield = BlastShape.groundYield(resistance) * .968;
            if (offset.q > yield * yield) continue;
            gain += p.getY() >= floor ? 3 : 1;
        }
        return gain;
    }

    static float resistance(StormRingNavigation.Terrain terrain, BlockPos p) {
        var state = terrain.getBlockState(p);
        if (state.isAir() || !state.getFluidState().isEmpty() || state.getDestroySpeed(terrain,p) < 0
                || StormGeodeSeed.crystal(state)) return -1;
        return state.getBlock().getExplosionResistance();
    }
}
