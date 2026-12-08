package com.iridium126.createmanaindustry.braid;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvent;

/** Plays the event supplied by the widget using the same volume and pitch as Fabric owo. */
public final class BraidSounds {
    private BraidSounds() {
    }

    public static void play(SoundEvent sound) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, 1));
    }
}
