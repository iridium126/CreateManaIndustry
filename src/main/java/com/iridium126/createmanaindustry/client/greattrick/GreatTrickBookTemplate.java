package com.iridium126.createmanaindustry.client.greattrick;

import com.iridium126.createmanaindustry.compat.trickster.anima.AnimaMath;
import com.iridium126.createmanaindustry.compat.trickster.fragment.GreatTrickGlyph;
import com.iridium126.createmanaindustry.compat.trickster.greattrick.GreatTricks;
import dev.enjarai.trickster.ClientUtils;
import dev.enjarai.trickster.feyflower.braid.PloyCostWidget;
import dev.enjarai.trickster.render.CircleRenderer;
import dev.enjarai.trickster.spell.mana.type.Manae;
import fish.trans.feyflower.client.md.FeyflowerCompiler;
import fish.trans.feyflower.client.md.template.HtmlPrerenderedTemplateHandler;
import fish.trans.feyflower.client.md.template.TemplateHandler.Args;
import io.wispforest.owo.braid.core.Alignment;
import io.wispforest.owo.braid.core.Color;
import io.wispforest.owo.braid.core.Insets;
import io.wispforest.owo.braid.framework.widget.Widget;
import io.wispforest.owo.braid.widgets.basic.Align;
import io.wispforest.owo.braid.widgets.basic.CustomDraw;
import io.wispforest.owo.braid.widgets.basic.Padding;
import io.wispforest.owo.braid.widgets.basic.Sized;
import io.wispforest.owo.braid.widgets.basic.Tooltip;
import io.wispforest.owo.braid.widgets.flex.Column;
import io.wispforest.owo.braid.widgets.flex.CrossAxisAlignment;
import io.wispforest.owo.braid.widgets.flex.MainAxisAlignment;
import io.wispforest.owo.braid.widgets.label.Label;
import io.wispforest.owo.braid.widgets.label.LabelStyle;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

public final class GreatTrickBookTemplate implements HtmlPrerenderedTemplateHandler {
    private static final int WIDTH = 145;
    private static final int HEIGHT = 102;
    private static final int GLYPH_SIZE = 54;
    private static final LabelStyle TEXT = new LabelStyle(Alignment.CENTER, Color.rgb(0x444444), Style.EMPTY, false);

    @Override
    public Widget common(FeyflowerCompiler<?> compiler, Args args) throws Exception {
        var id = ResourceLocation.parse(args.getOrThrow("id"));
        var trick = GreatTricks.REGISTRY.get(id);
        if (trick == null) {
            throw new IllegalArgumentException("Unknown Great Trick " + id);
        }

        var glyph = new GreatTrickGlyph(trick.pattern());
        var signature = Component.empty();
        for (var input : trick.inputTypes()) {
            if (!signature.getSiblings().isEmpty()) {
                signature.append(", ");
            }
            signature.append(input.asText());
        }
        signature.append(" → ").append(trick.outputType().asText());
        var estimate = trick.estimateAnimaCost(List.of());
        var cost = estimate.isPresent() ? AnimaMath.format(estimate.getAsLong()) + " Anima"
                : trick.costDescription().getString();
        var tooltip = Component.translatable("createmanaindustry.great_trick.costs_anima")
                .append("\n")
                .append(Component.literal(cost).withStyle(ChatFormatting.GRAY));
        if (ClientUtils.hasAdvancement(ResourceLocation.fromNamespaceAndPath("trickster", "unusual_mana"))) {
            tooltip.append("\n\n").append(Component.translatable("trickster.mana_cost.type",
                    Component.literal("Anima").withStyle(style -> style.withColor(0x4da6ff))));
        }

        var glyphRenderer = new GreatGlyphRenderer();
        var circle = new CircleRenderer(true, false, 0);
        circle.setColor(0, 0, 0);
        circle.setMousePosition(-9999, -9999);
        var pattern = new Align(Alignment.CENTER, new Sized(GLYPH_SIZE, GLYPH_SIZE, new CustomDraw((context, transform) -> {
            var radius = GLYPH_SIZE / 2f;
            glyphRenderer.render(glyph, context.pose(), context.bufferSource(), radius, radius,
                    radius * CircleRenderer.PATTERN_TO_PART_RATIO, 0.9f, 0.5f, Vec3.ZERO,
                    Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false), circle);
        })));

        // Trickster's cost bar, icon and hover regions; only the resource text differs.
        var costBar = new Padding(Insets.vertical(3), new Tooltip(tooltip, new PloyCostWidget(cost, Manae.TRADITIONAL)));

        return new Align(Alignment.TOP, new Padding(Insets.all(3),
                new Column(MainAxisAlignment.START, CrossAxisAlignment.CENTER,
                        new Label(TEXT, true, glyph.asText()), pattern,
                        new Label(TEXT, true, signature.withStyle(style -> style.withFont(Minecraft.UNIFORM_FONT))),
                        costBar)));
    }

    @Override
    public int getWidth(Args args) {
        return WIDTH;
    }

    @Override
    public int getHeight(Args args) {
        return HEIGHT;
    }

    @Override
    public String getName(Args args) throws Exception {
        return "great-trick-" + args.getOrThrow("id").replace(':', '.');
    }
}
