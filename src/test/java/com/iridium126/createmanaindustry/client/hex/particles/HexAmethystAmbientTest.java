package com.iridium126.createmanaindustry.client.hex.particles;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HexAmethystAmbientTest {
    @Test
    void usesTheUpstreamFaceDistributionAndRandomSequence() {
        BlockPos pos = new BlockPos(-33, 80, 2047);
        for (long seed = 0; seed < 64; seed++) {
            RandomSource upstream = RandomSource.create(seed);
            RandomSource thruster = RandomSource.create(seed);
            List<Vec3> actual = new ArrayList<>();
            HexAmethystAmbient.emit(pos, thruster, (x, y, z) -> actual.add(new Vec3(x, y, z)));
            assertEquals(upstreamPoints(pos, upstream), actual, "seed=" + seed);
            assertEquals(upstream.nextLong(), thruster.nextLong(), "seed=" + seed);
        }
        assertEquals(0x8932b8, HexAmethystAmbient.COLOR);
    }

    private static List<Vec3> upstreamPoints(BlockPos pos, RandomSource random) {
        Vec3 center = Vec3.atCenterOf(pos);
        List<Vec3> points = new ArrayList<>();
        for (Direction direction : Direction.values()) {
            int dx = direction.getStepX(), dy = direction.getStepY(), dz = direction.getStepZ();
            int count = random.nextInt(10) / 5;
            for (int i = 0; i < count; i++) {
                double x = center.x + (dx == 0 ? Mth.nextDouble(random, -0.5, 0.5) : dx * 0.55);
                double y = center.y + (dy == 0 ? Mth.nextDouble(random, -0.5, 0.5) : dy * 0.55);
                double z = center.z + (dz == 0 ? Mth.nextDouble(random, -0.5, 0.5) : dz * 0.55);
                points.add(new Vec3(x, y, z));
            }
        }
        return points;
    }
}
