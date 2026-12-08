package com.iridium126.createmanaindustry.client.greattrick;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.compat.trickster.greattrick.GreatMode;
import com.iridium126.createmanaindustry.compat.trickster.greattrick.GreatTricks;

import dev.enjarai.trickster.render.fragment.FragmentRenderer;
import dev.enjarai.trickster.screen.ScrollAndQuillScreen;
import fish.trans.feyflower.FeyflowerAPI;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;

public final class GreatTrickClient {
    private GreatTrickClient() {}
    public static boolean greatMode() {
        return Minecraft.getInstance().screen instanceof ScrollAndQuillScreen screen
                && ((GreatMode)(Object)screen.getScreenHandler().initialData).cmi$greatMode();
    }
    public static void register() {
        FragmentRenderer.register(GreatTricks.GLYPH, new GreatGlyphRenderer());
        if (ModList.get().isLoaded("feyflower")) {
            FeyflowerAPI.registerTemplate(CreateManaIndustry.modLoc("great-trick"), new GreatTrickBookTemplate());
        }
    }
    public static void save(dev.enjarai.trickster.spell.SpellPart root) {
        if (Minecraft.getInstance().screen instanceof ScrollAndQuillScreen screen)
            screen.getScreenHandler().updateSpell(root);
    }
}
