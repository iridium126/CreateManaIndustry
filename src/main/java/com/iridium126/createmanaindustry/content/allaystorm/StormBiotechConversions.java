package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.ItemStackHandler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The optional Create-Biotech 2.0.1 server integration is resolved only for a ritual. */
final class StormBiotechConversions {
    private static final String ROOT = "com.nobodiiiii.createbiotech.content.allay.";

    private StormBiotechConversions() {}

    static void collect(ServerLevel level, Collection<Entity> entities, List<BlockEntity> blocks,
                        List<StormSummoning.Source> sources) throws ReflectiveOperationException {
        Class<?> taskType = Class.forName(ROOT + "logistics.courier.AllayCourierTask");
        Class<?> manager = Class.forName(ROOT + "logistics.courier.AllayCourierTaskManager");
        Class<?> storageType = Class.forName(ROOT + "logistics.courier.AllayCourierTaskSavedData");
        Class<?> courierType = Class.forName(ROOT + "entity.courier.AllayCourierEntity");
        Class<?> portType = Class.forName(ROOT + "block.allayport.AllayPortBlockEntity");
        Class<?> queueType = Class.forName(ROOT + "block.allayport.AllayPortReturnQueue");
        var storage = (SavedData) storageType.getMethod("getOrCreate", MinecraftServer.class)
                .invoke(null, level.getServer());
        var tasks = (List<?>) storageType.getMethod("getTasks").invoke(storage);
        var activeEntities = (Map<?, ?>) field(manager, "courierEntities").get(null);
        var taskId = taskType.getMethod("id");
        var taskDimension = taskType.getMethod("currentDimension");
        var taskPosition = taskType.getMethod("position");
        var taskRemoved = taskType.getMethod("isRemoved");
        var cargo = taskType.getMethod("box");
        var packageStack = courierType.getMethod("getPackage");
        var carrierInventory = portType.getMethod("getCarrierInventory");
        var returnQueue = field(portType, "returnQueue");
        var pending = field(queueType, "pendingReturnCarriers");
        var portExit = method(portType, "getCourierSpawnPosition");
        var portDirection = method(portType, "getCourierLaunchDirection");

        for (var task : List.copyOf(tasks)) {
            if ((boolean) taskRemoved.invoke(task) || !level.dimension().equals(taskDimension.invoke(task))) continue;
            var position = (Vec3) taskPosition.invoke(task);
            if (!StormSummoning.loaded(level, position)) continue;
            var id = (UUID) taskId.invoke(task);
            var entity = (Entity) activeEntities.get(id);
            if (entity != null && (!entity.isAlive() || entity.level() != level)) entity = null;
            var courier = entity;
            var state = courier == null ? new CompoundTag() : vanillaState(courier);
            var box = ((ItemStack) cargo.invoke(task)).copy();
            sources.add(new StormSummoning.Source(StormSummoning.Kind.COURIER, "task:" + id, position,
                    courier == null ? id : courier.getUUID(), null, state,
                    () -> tasks.contains(task), StormSummoning::unchanged, () -> {
                        tasks.remove(task);
                        storage.setDirty();
                        activeEntities.remove(id);
                        if (courier != null) courier.discard();
                    }, box));
        }

        for (var entity : entities) {
            if (!courierType.isInstance(entity) || !entity.isAlive()
                    || !StormSummoning.loaded(level, entity.position())) continue;
            var data = entity.saveWithoutId(new CompoundTag());
            if (data.hasUUID("CourierTaskId")) continue;
            var id = entity.getUUID();
            sources.add(new StormSummoning.Source(StormSummoning.Kind.COURIER, "courier:" + id,
                    entity.position(), id, null, vanillaState(data), entity::isAlive,
                    StormSummoning::unchanged, entity::discard, ((ItemStack) packageStack.invoke(entity)).copy()));
        }

        for (var block : blocks) {
            if (!portType.isInstance(block) || block.isRemoved()) continue;
            var inventory = (ItemStackHandler) carrierInventory.invoke(block);
            var carriers = inventory.getStackInSlot(0);
            if (carriers.isEmpty()) continue;
            var queue = (Deque<?>) pending.get(returnQueue.get(block));
            var opening = (Vec3) portExit.invoke(block);
            var direction = (Vec3) portDirection.invoke(block);
            var position = StormMaterialization.landing(level, opening.add(direction.scale(.75)));
            if (position == null) continue;
            for (int i = 0; i < carriers.getCount(); i++) {
                sources.add(new StormSummoning.Source(StormSummoning.Kind.COURIER,
                        "port:" + block.getBlockPos().asLong() + ":" + i, position, null, null,
                        new CompoundTag(), () -> !block.isRemoved() && !inventory.getStackInSlot(0).isEmpty(),
                        () -> {
                            var previous = inventory.getStackInSlot(0).copy();
                            if (inventory.extractItem(0, 1, false).isEmpty()) return null;
                            return () -> inventory.setStackInSlot(0, previous);
                        }, () -> {
                            queue.pollFirst();
                            block.setChanged();
                        }, ItemStack.EMPTY));
            }
        }
    }

    private static CompoundTag vanillaState(Entity courier) {
        return vanillaState(courier.saveWithoutId(new CompoundTag()));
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

    private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
        Field result = owner.getDeclaredField(name);
        result.setAccessible(true);
        return result;
    }

    private static Method method(Class<?> owner, String name) throws ReflectiveOperationException {
        Method result = owner.getDeclaredMethod(name);
        result.setAccessible(true);
        return result;
    }
}
