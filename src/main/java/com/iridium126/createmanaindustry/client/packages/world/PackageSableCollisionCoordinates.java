package com.iridium126.createmanaindustry.client.packages.world;


import net.minecraft.core.BlockPos;

/** Converts a plot's parent-storage block coordinate to EmbeddedPlotLevelAccessor coordinates. */
public final class PackageSableCollisionCoordinates {
    private PackageSableCollisionCoordinates() {}

    public static BlockPos.MutableBlockPos contextPosition(BlockPos storagePosition, BlockPos center,
                                                     BlockPos.MutableBlockPos target) {
        return target.set(storagePosition.getX() - center.getX(), storagePosition.getY() - center.getY(),
                storagePosition.getZ() - center.getZ());
    }
}
