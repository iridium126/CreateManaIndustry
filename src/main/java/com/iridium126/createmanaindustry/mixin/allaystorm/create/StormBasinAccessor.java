package com.iridium126.createmanaindustry.mixin.allaystorm.create;

import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import net.minecraft.world.item.ItemStack;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BasinBlockEntity.class)
public interface StormBasinAccessor {
    @Accessor("spoutputBuffer") List<ItemStack> cmi$spoutputBuffer();
}
