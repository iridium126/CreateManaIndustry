package com.iridium126.createmanaindustry.mixin.allaystorm.biotech;

import com.nobodiiiii.createbiotech.content.allay.entity.courier.AllayCourierEntity;
import com.nobodiiiii.createbiotech.content.allay.logistics.courier.AllayCourierTask;
import com.nobodiiiii.createbiotech.content.allay.logistics.courier.AllayCourierTaskManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Map;
import java.util.UUID;

@Mixin(value = AllayCourierTaskManager.class, remap = false)
public interface BiotechCourierTasks {
    @Accessor("courierEntities")
    static Map<UUID, AllayCourierEntity> cmi$activeCouriers() {
        throw new AssertionError();
    }

    @Invoker("removeCourier")
    static void cmi$removeCourier(AllayCourierTask task) {
        throw new AssertionError();
    }
}
