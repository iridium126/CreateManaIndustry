package com.iridium126.createmanaindustry.infrastructure.config;

import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.common.TranslatableEnum;

/** Impact volumetric quality, in the same order as the reference demo. */
public enum GeodeImpactQuality implements TranslatableEnum {
    LOW, MED, HIGH, ULTRA;

    @Override
    public Component getTranslatedName() {
        return Component.translatable("createmanaindustry.configuration.geodeImpactQuality." + name());
    }
}
