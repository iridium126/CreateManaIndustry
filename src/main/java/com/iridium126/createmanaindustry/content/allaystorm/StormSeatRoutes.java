package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.core.BlockPos;

/** Signed ten-bit offsets shared by static entrance routes on all backends. */
final class StormSeatRoutes {
    private StormSeatRoutes() {}

    static int pack(BlockPos point, BlockPos anchor) {
        int x = point.getX() - anchor.getX();
        int y = point.getY() - anchor.getY();
        int z = point.getZ() - anchor.getZ();
        return (x & 1023) | ((y & 1023) << 10) | ((z & 1023) << 20);
    }
}
