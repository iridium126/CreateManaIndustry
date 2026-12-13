package com.iridium126.createmanaindustry.mixin.hexcasting;

import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.allay.AllayAi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Re-runs vanilla's activity registration on an existing allay brain.
 * <p>
 * {@code HexAPI.brainsweep} calls {@code Mob.removeFreeWill()}, which clears
 * every behaviour of the brain; allays have no goal-selector goals at all, so
 * that wipe is the whole mind. {@code AllayAi.makeBrain} is the only code that
 * knows the activity set, and it is {@code protected static} -- this invoker
 * gives {@code OpReturnMind} a way back without duplicating vanilla AI.
 */
@Mixin(AllayAi.class)
public interface AllayAiInvoker {

    @Invoker("makeBrain")
    static Brain<?> cmi$makeBrain(Brain<Allay> brain) {
        throw new AssertionError();
    }
}
