package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.world.phys.Vec3;

public interface BiotechPortAccess {
    Vec3 cmi$courierSpawnPosition();
    Vec3 cmi$courierLaunchDirection();
    void cmi$bindReturnRemoval(Runnable removePendingReturn);
    void cmi$removePendingReturn();
}
