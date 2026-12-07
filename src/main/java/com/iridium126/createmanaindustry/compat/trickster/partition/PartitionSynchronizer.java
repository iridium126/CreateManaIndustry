package com.iridium126.createmanaindustry.compat.trickster.partition;

import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionPacket;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCollision.Barrier;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/** Only changed fields are published after the initial, dimension-wide snapshot. */
final class PartitionSynchronizer {
    private record Change(Barrier barrier, boolean remove, boolean animate) {}
    private static final class Observer {
        ServerLevel level;
        final Map<UUID, ClientboundPartitionPacket> removals = new HashMap<>();
    }

    private static final Map<ServerLevel, Map<UUID, Change>> PENDING = new IdentityHashMap<>();
    // Respawn replaces the player but keeps their play connection.
    private static final Map<ServerGamePacketListenerImpl, Observer> OBSERVERS = new WeakHashMap<>();

    private PartitionSynchronizer() {}

    static void register() {
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> refresh(event));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> refresh(event));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerRespawnEvent event) -> refresh(event));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) OBSERVERS.remove(player.connection);
        });
    }

    static void created(ServerLevel level, Barrier barrier) {
        queue(level).put(barrier.id, new Change(barrier, false, true));
    }

    static void escapingChanged(ServerLevel level, Barrier barrier) {
        queue(level).putIfAbsent(barrier.id, new Change(barrier, false, false));
    }

    static void removed(ServerLevel level, Barrier barrier) {
        queue(level).put(barrier.id, new Change(barrier, true, false));
    }

    private static Map<UUID, Change> queue(ServerLevel level) {
        return PENDING.computeIfAbsent(level, ignored -> new LinkedHashMap<>());
    }

    static void flush(MinecraftServer server) {
        if (PENDING.isEmpty()) return;
        var worlds = PENDING.entrySet().iterator();
        while (worlds.hasNext()) {
            var world = worlds.next();
            var level = world.getKey();
            if (level.getServer() != server) continue;
            var changes = world.getValue();
            worlds.remove();
            if (level.players().isEmpty()) continue;
            for (var change : changes.values()) publish(level, change);
        }
    }

    private static boolean canObserve(ServerPlayer player) {
        return player.connection != null && player.connection.hasChannel(ClientboundPartitionPacket.TYPE);
    }

    private static void publish(ServerLevel level, Change change) {
        var barrier = change.barrier;
        var removal = removal(level, barrier);
        var batches = change.remove ? List.<ClientboundPartitionPacket>of() : snapshot(level, barrier, change.animate);
        for (var player : level.players()) {
            if (!canObserve(player)) continue;
            var observer = OBSERVERS.get(player.connection);
            if (observer == null || observer.level != level) {
                refresh(player);
                continue;
            }
            if (change.remove) {
                if (observer.removals.remove(barrier.id) != null) PacketDistributor.sendToPlayer(player, removal);
            } else {
                observer.removals.putIfAbsent(barrier.id, removal);
                send(player, batches);
            }
        }
    }

    private static void refresh(PlayerEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && canObserve(player)) refresh(player);
    }

    static void refresh(ServerPlayer player) {
        var observer = OBSERVERS.computeIfAbsent(player.connection, ignored -> new Observer());
        var level = player.serverLevel();
        var known = observer.removals.values().iterator();
        while (known.hasNext()) {
            var packet = known.next();
            if (observer.level == level && PartitionCollision.hasBarrier(level, packet.id())) continue;
            // These removals also cancel packets queued while a previous client level was loading.
            PacketDistributor.sendToPlayer(player, packet);
            known.remove();
        }
        observer.level = level;
        // Long-range teleport prediction needs all active fields in this dimension.
        for (var barrier : PartitionCollision.barriers(level)) {
            observer.removals.computeIfAbsent(barrier.id, ignored -> removal(level, barrier));
            send(player, snapshot(level, barrier, false));
        }
    }

    private static ClientboundPartitionPacket removal(ServerLevel level, Barrier barrier) {
        return new ClientboundPartitionPacket(level.dimension().location(), barrier.id,
                barrier.bounds, true, false, List.of());
    }

    private static List<ClientboundPartitionPacket> snapshot(ServerLevel level, Barrier barrier, boolean animate) {
        return batches(level.dimension().location(), barrier.id, barrier.bounds, animate, barrier.escapingSnapshot());
    }

    private static List<ClientboundPartitionPacket> batches(ResourceLocation dimension, UUID id,
            PartitionBounds bounds, boolean animate, List<UUID> escaping) {
        if (escaping.size() <= 1024)
            return List.of(new ClientboundPartitionPacket(dimension, id, bounds, false, animate, escaping, false));
        var packets = new ArrayList<ClientboundPartitionPacket>((escaping.size() - 1) / 1024 + 1);
        for (int index = 0; index < escaping.size(); index += 1024) {
            packets.add(new ClientboundPartitionPacket(dimension, id, bounds, false, animate,
                    escaping.subList(index, Math.min(index + 1024, escaping.size())), index != 0));
        }
        return packets;
    }

    private static void send(ServerPlayer player, List<ClientboundPartitionPacket> packets) {
        for (var packet : packets) PacketDistributor.sendToPlayer(player, packet);
    }

    static void stopped(MinecraftServer server) {
        PENDING.keySet().removeIf(level -> level.getServer() == server);
        OBSERVERS.values().removeIf(observer -> observer.level != null && observer.level.getServer() == server);
    }
}
