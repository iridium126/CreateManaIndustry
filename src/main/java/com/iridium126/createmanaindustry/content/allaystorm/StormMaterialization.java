package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.UUID;

final class StormMaterialization extends SavedData {
    private static final String MARKER = "CMIStormDispersal";
    private static final Factory<StormMaterialization> FACTORY =
            new Factory<>(StormMaterialization::new, StormMaterialization::load);

    record Pending(UUID entity, Vec3 preferred, Vec3 center, CompoundTag state) {}
    private final LinkedHashMap<UUID, Pending> pending = new LinkedHashMap<>();

    static StormMaterialization get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(FACTORY, "cmi_storm_survivors");
    }

    void enqueue(UUID member, Pending restore) {
        if (pending.putIfAbsent(member, restore) == null) setDirty();
    }

    void tick(ServerLevel level) {
        var entries = pending.entrySet().stream().limit(32).toList();
        for (var entry : entries) {
            pending.remove(entry.getKey());
            if (spawn(level, entry.getKey(), entry.getValue())) setDirty();
            else pending.put(entry.getKey(), entry.getValue());
        }
    }

    private static boolean spawn(ServerLevel level, UUID member, Pending restore) {
        var existing = level.getEntity(restore.entity());
        if (existing != null)
            return existing instanceof Allay && existing.getPersistentData().hasUUID(MARKER)
                    && member.equals(existing.getPersistentData().getUUID(MARKER));
        var allay = StormMemberProxy.actualAllay(level, restore.entity(), restore.preferred(), restore.state());
        var pos = landing(level, allay, restore.preferred());
        if (pos == null) pos = landing(level, allay, restore.center());
        if (pos == null) pos = landing(level, allay, Vec3.atBottomCenterOf(level.getSharedSpawnPos()));
        if (pos == null || !allay.isAlive()) return false;
        var chunk = new net.minecraft.world.level.ChunkPos(BlockPos.containing(pos));
        if (!level.areEntitiesLoaded(chunk.toLong())) return false;
        var known = com.iridium126.createmanaindustry.content.allaystorm.rift.RiftKnownEntities.column(level, chunk);
        for (var entity : known) if (entity.getUUID().equals(restore.entity()))
            return entity instanceof Allay && entity.getPersistentData().hasUUID(MARKER)
                    && member.equals(entity.getPersistentData().getUUID(MARKER));
        allay.setPos(pos);
        allay.getPersistentData().putUUID(MARKER, member);
        return level.addFreshEntity(allay);
    }

    static Vec3 landing(ServerLevel level, Vec3 near) {
        return landing(level, null, near);
    }

    private static Vec3 landing(ServerLevel level, Allay entity, Vec3 near) {
        if (safe(level, entity, near)) return near;
        var origin = BlockPos.containing(near);
        for (var block : BlockPos.withinManhattan(origin, 4, 6, 4)) {
            if (block.equals(origin)) continue;
            var point = Vec3.atBottomCenterOf(block).add(0, .125, 0);
            if (safe(level, entity, point)) return point;
        }
        return null;
    }

    private static boolean safe(ServerLevel level, Allay entity, Vec3 position) {
        if (!StormSummoning.loaded(level, position)) return false;
        var dimensions = EntityType.ALLAY.getDimensions();
        var bounds = (entity == null ? dimensions : dimensions.scale(entity.getScale())).makeBoundingBox(position);
        return level.hasChunksAt(BlockPos.containing(bounds.minX, bounds.minY, bounds.minZ),
                BlockPos.containing(bounds.maxX, bounds.maxY, bounds.maxZ))
                && level.getWorldBorder().isWithinBounds(bounds)
                && level.noCollision(entity, bounds) && !level.containsAnyLiquid(bounds);
    }

    static StormMaterialization load(CompoundTag tag, HolderLookup.Provider registries) {
        var result = new StormMaterialization();
        for (Tag value : tag.getList("Pending", Tag.TAG_COMPOUND)) {
            var row = (CompoundTag) value;
            if (row.hasUUID("Member") && row.hasUUID("UUID"))
                result.pending.put(row.getUUID("Member"), new Pending(row.getUUID("UUID"),
                        readPosition(row.getCompound("Position")), readPosition(row.getCompound("Center")),
                        row.getCompound("Entity")));
        }
        return result;
    }

    private static Vec3 readPosition(CompoundTag tag) {
        return new Vec3(tag.getDouble("X"), tag.getDouble("Y"), tag.getDouble("Z"));
    }

    private static CompoundTag writePosition(Vec3 pos) {
        var tag = new CompoundTag();
        tag.putDouble("X", pos.x);
        tag.putDouble("Y", pos.y);
        tag.putDouble("Z", pos.z);
        return tag;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var rows = new ListTag();
        pending.forEach((member, restore) -> {
            var row = new CompoundTag();
            row.putUUID("Member", member);
            row.putUUID("UUID", restore.entity());
            row.put("Position", writePosition(restore.preferred()));
            row.put("Center", writePosition(restore.center()));
            row.put("Entity", restore.state());
            rows.add(row);
        });
        tag.put("Pending", rows);
        return tag;
    }
}
