package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.Arrays;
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

final class StormStructureData extends SavedData {
    private static final Factory<StormStructureData> FACTORY = new Factory<>(StormStructureData::new, StormStructureData::load);
    final Map<UUID, Entry> bodies = new HashMap<>();
    final Map<ResourceLocation, Dig> trials = new HashMap<>();

    record Dig(long epoch, long chunk, long started, long[] absorbed) {
        Dig(long epoch, long chunk, long started) { this(epoch, chunk, started, new long[0]); }
        Dig {
            absorbed = absorbed == null ? new long[0] : absorbed.clone();
        }
        @Override public boolean equals(Object other) {
            return other instanceof Dig dig && epoch == dig.epoch && chunk == dig.chunk
                    && started == dig.started && Arrays.equals(absorbed, dig.absorbed);
        }
        @Override public int hashCode() {
            int result = Long.hashCode(epoch);
            result = 31 * result + Long.hashCode(chunk);
            result = 31 * result + Long.hashCode(started);
            return 31 * result + Arrays.hashCode(absorbed);
        }
    }

    void trial(ResourceLocation dimension, Dig dig) {
        var old = dig == null ? trials.remove(dimension) : trials.put(dimension, dig);
        if (!java.util.Objects.equals(old, dig)) setDirty();
    }

    record Entry(ResourceLocation dimension, BlockPos origin) {}

    static StormStructureData get(MinecraftServer server) {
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

    static StormStructureData load(CompoundTag tag, HolderLookup.Provider unused) {
        var data = new StormStructureData();
        for (Tag item : tag.getList("Geodes", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) item;
            var dimension = ResourceLocation.tryParse(entry.getString("Dimension"));
            if (dimension != null && entry.hasUUID("Id")) data.bodies.put(entry.getUUID("Id"),
                    new Entry(dimension, BlockPos.of(entry.getLong("Origin"))));
        }
        for (Tag item : tag.getList("TrialDigs", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) item;
            var dimension = ResourceLocation.tryParse(entry.getString("Dimension"));
            if (dimension != null) data.trials.put(dimension,
                    new Dig(entry.getLong("Epoch"), entry.getLong("Chunk"), entry.getLong("Started"),
                            entry.getLongArray("Absorbed")));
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
        var digs = new ListTag();
        trials.forEach((dimension, dig) -> {
            var entry = new CompoundTag();
            entry.putString("Dimension", dimension.toString());
            entry.putLong("Epoch", dig.epoch);
            entry.putLong("Chunk", dig.chunk);
            entry.putLong("Started", dig.started);
            entry.putLongArray("Absorbed", dig.absorbed);
            digs.add(entry);
        });
        tag.put("TrialDigs", digs);
        return tag;
    }
}

