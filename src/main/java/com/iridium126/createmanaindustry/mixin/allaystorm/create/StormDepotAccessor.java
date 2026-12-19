package com.iridium126.createmanaindustry.mixin.allaystorm.create;

import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(DepotBehaviour.class)
public interface StormDepotAccessor {
    @Accessor("incoming") List<TransportedItemStack> cmi$incoming();
    @Accessor("processingOutputBuffer") ItemStackHandler cmi$processingOutputBuffer();
}
