package com.iridium126.createmanaindustry.content.burner;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Items and blocks hold a reference to the same, single-use allay record. */
public final class BurnerCaptures extends SavedData {
    public static final String KEY = "CapturedAllay";
    private static final Factory<BurnerCaptures> FACTORY = new Factory<>(BurnerCaptures::new, BurnerCaptures::load);
    private final Map<UUID, Captured> captures = new HashMap<>();

    public record Captured(UUID original, CompoundTag state) {}

    public static BurnerCaptures get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, "cmi_burner_allays");
    }

    public UUID add(UUID original, CompoundTag state) {
        UUID token = UUID.randomUUID();
        captures.put(token, new Captured(original, state.copy()));
        setDirty();
        return token;
    }

    public Captured find(UUID token) {
        return captures.get(token);
    }

    public void consume(UUID token) {
        if (captures.remove(token) != null) setDirty();
    }

    public static UUID token(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return null;
        return token(data.copyTag());
    }

    public static UUID token(CompoundTag data) {
        return data != null && data.hasUUID(KEY) ? data.getUUID(KEY) : null;
    }

    public static void attach(ItemStack stack, UUID token) {
        if (token != null) CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putUUID(KEY, token));
    }

    public static BurnerCaptures load(CompoundTag tag, HolderLookup.Provider registries) {
        var result = new BurnerCaptures();
        for (Tag value : tag.getList("Captures", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) value;
            if (row.hasUUID("Token") && row.hasUUID("Original"))
                result.captures.put(row.getUUID("Token"), new Captured(row.getUUID("Original"), row.getCompound("Entity")));
        }
        return result;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var rows = new ListTag();
        captures.forEach((token, capture) -> {
            var row = new CompoundTag();
            row.putUUID("Token", token);
            row.putUUID("Original", capture.original());
            row.put("Entity", capture.state());
            rows.add(row);
        });
        tag.put("Captures", rows);
        return tag;
    }
}
