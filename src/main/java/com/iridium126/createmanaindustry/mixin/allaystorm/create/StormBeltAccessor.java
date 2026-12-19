package com.iridium126.createmanaindustry.mixin.allaystorm.create;

import com.simibubi.create.content.kinetics.belt.transport.BeltInventory;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BeltInventory.class)
public interface StormBeltAccessor {
    @Accessor("toInsert") List<TransportedItemStack> cmi$toInsert();
    @Accessor("toRemove") List<TransportedItemStack> cmi$toRemove();
}
