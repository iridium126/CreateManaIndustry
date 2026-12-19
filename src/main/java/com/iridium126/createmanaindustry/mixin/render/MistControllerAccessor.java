package com.iridium126.createmanaindustry.mixin.render;

import com.simibubi.create.content.contraptions.ControlledContraptionEntity;
import com.simibubi.create.content.contraptions.IControlContraption;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value=ControlledContraptionEntity.class, remap=false)
public interface MistControllerAccessor {
    @Invoker("getController")
    IControlContraption cmi$mistController();
}
