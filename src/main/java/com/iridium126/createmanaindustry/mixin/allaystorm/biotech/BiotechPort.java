package com.iridium126.createmanaindustry.mixin.allaystorm.biotech;

import com.iridium126.createmanaindustry.content.allaystorm.BiotechPortAccess;
import com.nobodiiiii.createbiotech.content.allay.block.allayport.AllayPortBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = AllayPortBlockEntity.class, remap = false)
public abstract class BiotechPort implements BiotechPortAccess {
    @Unique private Runnable cmi$removePendingReturn;

    @Override
    public void cmi$bindReturnRemoval(Runnable removePendingReturn) {
        cmi$removePendingReturn = removePendingReturn;
    }

    @Override
    public void cmi$removePendingReturn() {
        cmi$removePendingReturn.run();
    }

    @Override
    @Invoker("getCourierSpawnPosition")
    public abstract Vec3 cmi$courierSpawnPosition();

    @Override
    @Invoker("getCourierLaunchDirection")
    public abstract Vec3 cmi$courierLaunchDirection();
}
