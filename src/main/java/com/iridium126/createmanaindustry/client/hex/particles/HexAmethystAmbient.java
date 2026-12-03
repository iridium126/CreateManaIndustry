package com.iridium126.createmanaindustry.client.hex.particles;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

/** The ambient emission used by Hexcasting's budding amethyst animation tick. */
public final class HexAmethystAmbient {
    public static final int COLOR = 0x8932b8;
    private static final Direction[] DIRECTIONS = Direction.values();

    private HexAmethystAmbient() {}

    @FunctionalInterface
    public interface Sink {
        void add(double x, double y, double z);
    }

    public static void emit(BlockPos pos, RandomSource random, Sink sink) {
        double centerX = pos.getX() + 0.5, centerY = pos.getY() + 0.5, centerZ = pos.getZ() + 0.5;
        for (Direction direction : DIRECTIONS) {
            if (random.nextInt(10) < 5) continue;
            int dx = direction.getStepX(), dy = direction.getStepY(), dz = direction.getStepZ();
            double x = centerX + (dx == 0 ? Mth.nextDouble(random, -0.5, 0.5) : dx * 0.55);
            double y = centerY + (dy == 0 ? Mth.nextDouble(random, -0.5, 0.5) : dy * 0.55);
            double z = centerZ + (dz == 0 ? Mth.nextDouble(random, -0.5, 0.5) : dz * 0.55);
            sink.add(x, y, z);
        }
    }
}
