package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.mixin.allaystorm.biotech.BiotechCourierIdentity;
import com.iridium126.createmanaindustry.mixin.allaystorm.biotech.BiotechCourierTasks;
import com.nobodiiiii.createbiotech.content.allay.block.allayport.AllayPortBlockEntity;
import com.nobodiiiii.createbiotech.content.allay.entity.courier.AllayCourierEntity;
import com.nobodiiiii.createbiotech.content.allay.logistics.courier.AllayCourierTaskSavedData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.Collection;
import java.util.List;

/** Only loaded after the optional Create-Biotech version has been checked. */
final class StormBiotechConversions {
    private StormBiotechConversions() {}

    static void collect(ServerLevel level, Collection<Entity> entities, List<BlockEntity> blocks,
                        List<StormSummoning.Source> sources) {
        var storage = AllayCourierTaskSavedData.getOrCreate(level.getServer());
        var tasks = storage.getTasks();
        var activeCouriers = BiotechCourierTasks.cmi$activeCouriers();
        for (var task : tasks) {
            if (task.isRemoved() || !level.dimension().equals(task.currentDimension())) continue;
            var position = task.position();
            if (!StormSummoning.loaded(level, position)) continue;
            var id = task.id();
            var active = activeCouriers.get(id);
            var courier = active != null && active.isAlive() && active.level() == level ? active : null;
            var state = courier == null ? new CompoundTag() : vanillaState(courier.saveWithoutId(new CompoundTag()));
            sources.add(new StormSummoning.Source(StormSummoning.Kind.COURIER, "task:" + id, position,
                    courier == null ? id : courier.getUUID(), null, state,
                    () -> !task.isRemoved() && tasks.contains(task) && level.dimension().equals(task.currentDimension())
                            && position.equals(task.position()) && StormSummoning.loaded(level, position),
                    StormSummoning::unchanged, () -> {
                        tasks.remove(task);
                        storage.markDirty();
                        BiotechCourierTasks.cmi$removeCourier(task);
                    }, task.box().copy()));
        }

        for (var entity : entities) {
            if (!(entity instanceof AllayCourierEntity courier) || !courier.isAlive()
                    || ((BiotechCourierIdentity) courier).cmi$taskId() != null
                    || !StormSummoning.loaded(level, courier.position())) continue;
            var id = courier.getUUID();
            var position = courier.position();
            sources.add(new StormSummoning.Source(StormSummoning.Kind.COURIER, "courier:" + id,
                    position, id, null, vanillaState(courier.saveWithoutId(new CompoundTag())),
                    () -> courier.isAlive() && courier.level() == level && position.equals(courier.position())
                            && ((BiotechCourierIdentity) courier).cmi$taskId() == null && StormSummoning.loaded(level, position),
                    StormSummoning::unchanged, courier::discard, courier.getPackage().copy()));
        }

        for (var block : blocks) {
            if (!(block instanceof AllayPortBlockEntity port) || port.isRemoved()) continue;
            var inventory = port.getCarrierInventory();
            var carriers = inventory.getStackInSlot(0);
            if (carriers.isEmpty()) continue;
            var access = (BiotechPortAccess) port;
            var opening = access.cmi$courierSpawnPosition();
            var direction = access.cmi$courierLaunchDirection();
            var position = StormMaterialization.landing(level, opening.add(direction.scale(.75)));
            if (position == null) continue;
            for (int i = 0; i < carriers.getCount(); i++) {
                sources.add(new StormSummoning.Source(StormSummoning.Kind.COURIER,
                        "port:" + port.getBlockPos().asLong() + ":" + String.format(java.util.Locale.ROOT, "%02d", i),
                        position, null, null, new CompoundTag(),
                        () -> !port.isRemoved() && StormSummoning.loaded(level, position)
                                && level.getBlockEntity(port.getBlockPos()) == port && !inventory.getStackInSlot(0).isEmpty(),
                        () -> {
                            var previous = inventory.getStackInSlot(0).copy();
                            if (inventory.extractItem(0, 1, false).isEmpty()) return null;
                            return () -> inventory.setStackInSlot(0, previous);
                        }, () -> {
                            access.cmi$removePendingReturn();
                            port.setChanged();
                        }, ItemStack.EMPTY));
            }
        }
    }

    private static CompoundTag vanillaState(CompoundTag data) {
        var hands = data.getList("HandItems", Tag.TAG_COMPOUND);
        if (!hands.isEmpty()) hands.set(0, new CompoundTag());
        data.remove("Package");
        data.remove("CourierTaskId");
        data.remove("Phase");
        data.remove("Mission");
        data.remove("LaunchDirection");
        data.remove("NoAI");
        return data;
    }
}
