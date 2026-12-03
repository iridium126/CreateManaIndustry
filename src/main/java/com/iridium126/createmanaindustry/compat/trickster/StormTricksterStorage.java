package com.iridium126.createmanaindustry.compat.trickster;

import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import dev.enjarai.trickster.item.component.EntityStorageComponent;
import dev.enjarai.trickster.item.component.ModComponents;
import dev.enjarai.trickster.spell.SpellContext;
import dev.enjarai.trickster.spell.exception.blunder.InvalidEntityBlunder;
import dev.enjarai.trickster.spell.fragment.EntityFragment;
import dev.enjarai.trickster.spell.fragment.VectorFragment;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class StormTricksterStorage extends SavedData {
    private static final String TOKEN = "CMIStormMember";
    private static final Factory<StormTricksterStorage> FACTORY =
            new Factory<>(StormTricksterStorage::new, StormTricksterStorage::load);

    private record Captured(ResourceLocation dimension, UUID member, CompoundTag state) {}

    private final Map<UUID, Captured> stored = new HashMap<>();
    private final Set<UUID> releasing = new HashSet<>();

    private static StormTricksterStorage get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, "cmi_storm_entity_storage");
    }

    public static boolean seal(StormMemberProxy member, CompoundTag itemTag) {
        var level = (ServerLevel) member.level();
        if (!member.memberAlive()) throw new InvalidEntityBlunder();
        var storage = get(level);
        var token = UUID.randomUUID();
        storage.stored.put(token, new Captured(level.dimension().location(), member.getUUID(), member.capturedState()));
        storage.setDirty();
        itemTag.putUUID(TOKEN, token);
        return true;
    }

    public static UUID token(ItemStack item) {
        var component = item.get(ModComponents.ENTITY_STORAGE);
        if (component == null) return null;
        return component.nbt().filter(tag -> tag.hasUUID(TOKEN)).map(tag -> tag.getUUID(TOKEN)).orElse(null);
    }

    public static Optional<EntityFragment> release(SpellContext context, VectorFragment target, ItemStack item, UUID token) {
        var level = context.source().getWorld();
        var storage = get(level);
        var captured = storage.stored.get(token);
        if (captured == null || !storage.releasing.add(token)) throw new InvalidEntityBlunder();
        try {
            var pos = target.vector();
            var destination = new Vec3(pos.x(), pos.y(), pos.z());
            if (!Double.isFinite(pos.x()) || !Double.isFinite(pos.y()) || !Double.isFinite(pos.z()))
                throw new InvalidEntityBlunder();
            var block = BlockPos.containing(destination);
            if (level.isOutsideBuildHeight(block) || !level.hasChunkAt(block) || !level.getWorldBorder().isWithinBounds(block))
                throw new InvalidEntityBlunder();
            var allay = StormMemberProxy.actualAllay(level, captured.member, destination, captured.state);
            if (!allay.isAlive() || !level.noCollision(allay, allay.getBoundingBox())
                    || level.getEntity(captured.member) != null) throw new InvalidEntityBlunder();

            double distance = context.source().distanceTo(pos);
            try (var payment = Transaction.openOuter()) {
                context.useScaledMana((float) (2000 + Math.pow(distance, distance / 5)), payment);
                var origin = level.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, captured.dimension));
                boolean restore = origin == level && StormMemberProxy.isPaused(level, captured.member);
                boolean released = restore
                        ? StormMemberProxy.restore(level, captured.member, destination, captured.state)
                        : level.addFreshEntity(allay);
                if (!released) throw new InvalidEntityBlunder();
                if (!restore && origin != null) StormMemberProxy.finishStorageTransfer(origin, captured.member);
                storage.stored.remove(token);
                storage.setDirty();
                item.set(ModComponents.ENTITY_STORAGE, new EntityStorageComponent(Optional.empty()));
                payment.commit();
            }
            return Optional.of(EntityFragment.from(allay));
        } finally {
            storage.releasing.remove(token);
        }
    }

    private static StormTricksterStorage load(CompoundTag tag, HolderLookup.Provider registries) {
        var storage = new StormTricksterStorage();
        for (Tag value : tag.getList("Stored", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) value;
            var dimension = ResourceLocation.tryParse(entry.getString("Dimension"));
            if (dimension != null && entry.hasUUID("Token") && entry.hasUUID("Member"))
                storage.stored.put(entry.getUUID("Token"), new Captured(dimension, entry.getUUID("Member"), entry.getCompound("State")));
        }
        return storage;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        var entries = new ListTag();
        stored.forEach((uuid, captured) -> {
            var entry = new CompoundTag();
            entry.putUUID("Token", uuid);
            entry.putString("Dimension", captured.dimension.toString());
            entry.putUUID("Member", captured.member);
            entry.put("State", captured.state);
            entries.add(entry);
        });
        tag.put("Stored", entries);
        return tag;
    }
}
