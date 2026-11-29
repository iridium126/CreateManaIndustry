package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

final class StormGeodeData extends SavedData {
    private static final Factory<StormGeodeData> FACTORY = new Factory<>(StormGeodeData::new, StormGeodeData::load);
    final Map<UUID, Entry> bodies = new HashMap<>();

    record Entry(ResourceLocation dimension, BlockPos origin) {}

    static StormGeodeData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, "cmi_storm_geodes");
    }

    int free(int limit, int pending) {
        return Math.max(0, limit - bodies.size() - pending);
    }

    void add(UUID id, ResourceLocation dimension, BlockPos origin) {
        Entry value = new Entry(dimension, origin);
        if (!value.equals(bodies.put(id, value))) setDirty();
    }

    void remove(UUID id) {
        if (bodies.remove(id) != null) setDirty();
    }

    static StormGeodeData load(CompoundTag tag, HolderLookup.Provider unused) {
        var data = new StormGeodeData();
        for (Tag item : tag.getList("Geodes", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) item;
            var dimension = ResourceLocation.tryParse(entry.getString("Dimension"));
            if (dimension != null && entry.hasUUID("Id")) data.bodies.put(entry.getUUID("Id"),
                    new Entry(dimension, BlockPos.of(entry.getLong("Origin"))));
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider unused) {
        var list = new ListTag();
        for (var entry : bodies.entrySet()) {
            var value = new CompoundTag();
            value.putUUID("Id", entry.getKey());
            value.putString("Dimension", entry.getValue().dimension.toString());
            value.putLong("Origin", entry.getValue().origin.asLong());
            list.add(value);
        }
        tag.put("Geodes", list);
        return tag;
    }
}

