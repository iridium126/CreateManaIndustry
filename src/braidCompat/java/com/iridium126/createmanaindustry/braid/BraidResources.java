package com.iridium126.createmanaindustry.braid;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import io.wispforest.owo.ui.core.Color;
import io.wispforest.owo.ui.core.OwoUIDrawContext;
import io.wispforest.owo.ui.core.PositionedRectangle;
import io.wispforest.owo.ui.util.NinePatchTexture;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;

public final class BraidResources {
    public static final Logger LOGGER = LogUtils.getLogger();

    private BraidResources() {
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("owo", path);
    }

    public static void draw(ResourceLocation texture, OwoUIDrawContext context, int x, int y,
                            int width, int height, Color color) {
        float[] prior = RenderSystem.getShaderColor().clone();
        RenderSystem.setShaderColor(color.red(), color.green(), color.blue(), color.alpha());
        try {
            NinePatchTexture.draw(texture, context, x, y, width, height);
        } finally {
            RenderSystem.setShaderColor(prior[0], prior[1], prior[2], prior[3]);
        }
    }

    public static void draw(ResourceLocation texture, OwoUIDrawContext context, PositionedRectangle rect, Color color) {
        draw(texture, context, rect.x(), rect.y(), rect.width(), rect.height(), color);
    }
}
