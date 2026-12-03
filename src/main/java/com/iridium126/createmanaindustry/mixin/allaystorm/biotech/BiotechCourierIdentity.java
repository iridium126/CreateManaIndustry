package com.iridium126.createmanaindustry.mixin.allaystorm.biotech;

import com.nobodiiiii.createbiotech.content.allay.entity.courier.AllayCourierEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.UUID;

@Mixin(value = AllayCourierEntity.class, remap = false)
public interface BiotechCourierIdentity {
    @Accessor("taskId")
    UUID cmi$taskId();
}
