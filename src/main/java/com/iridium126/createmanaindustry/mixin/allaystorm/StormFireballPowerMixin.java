package com.iridium126.createmanaindustry.mixin.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import net.minecraft.world.entity.projectile.LargeFireball;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LargeFireball.class)
interface StormFireballPowerMixin extends StormInteractions.FireballPower {
    @Override @Accessor("explosionPower")
    int cmi$explosionPower();
}
