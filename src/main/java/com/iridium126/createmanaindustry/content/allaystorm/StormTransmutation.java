package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Durations in server ticks. All items in the hand change appearance together. */
final class StormTransmutation {
    private StormTransmutation() {}

    static int duration(ItemStack batch) {
        int count = batch.getCount();
        if (batch.is(Items.COBBLESTONE) || batch.is(Items.GRAVEL)) return 20 * count;
        if (batch.is(Items.SAND)) return 40 * count;
        if (batch.is(Items.GLASS)) return 80 * count;
        return 0;
    }

    static ItemStack advance(ItemStack batch) {
        int count = batch.getCount();
        if (batch.is(Items.COBBLESTONE)) return new ItemStack(Items.GRAVEL, count);
        if (batch.is(Items.GRAVEL)) return new ItemStack(Items.SAND, count);
        if (batch.is(Items.SAND)) return new ItemStack(Items.GLASS, count);
        if (batch.is(Items.GLASS)) return new ItemStack(Items.AMETHYST_BLOCK, count);
        throw new IllegalArgumentException("Unexpected warehouse material " + batch);
    }
}
