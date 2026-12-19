package com.iridium126.createmanaindustry.mixin.allaystorm.create;

import com.simibubi.create.content.logistics.depot.EjectorBlockEntity;
import net.createmod.catnip.data.IntAttached;
import net.minecraft.world.item.ItemStack;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EjectorBlockEntity.class)
public interface StormEjectorAccessor {
    @Accessor("launchedItems") List<IntAttached<ItemStack>> cmi$launchedItems();
}
