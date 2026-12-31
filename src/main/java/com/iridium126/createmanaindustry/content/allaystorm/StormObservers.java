package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

import java.util.Comparator;
import java.util.HashSet;

/** Reusable observer frame. Only attack candidates require deterministic UUID order. */
final class StormObservers {
    final List<ServerPlayer> active = new ArrayList<>();
    final Set<UUID> gpu = new HashSet<>();
    UUID authority;
    private final List<ServerPlayer> targets = new ArrayList<>();
    final List<ServerPlayer> columns = new ArrayList<>();
    final List<ServerPlayer> rings = new ArrayList<>();
    final List<ServerPlayer> sky = new ArrayList<>();
    private static final Comparator<ServerPlayer> ORDER = Comparator.comparing(ServerPlayer::getUUID);

    List<ServerPlayer> candidates(StormAttackKind kind, boolean geodes) {
        return switch (kind) {
            case COLUMNS -> columns;
            case RING -> rings;
            case HELIX, DOME -> sky;
            case GEODE, SPHERE -> geodes ? sky : List.of();
        };
    }

    void clear() {
        authority = null;
        gpu.clear();
        active.clear();
        targets.clear();
        columns.clear();
        rings.clear();
        sky.clear();
    }

    void collect(StormRuntime rt, int count) {
        clear();
        var level = rt.level;
        long now = level.getGameTime();
        for (var entry : rt.tracks.entrySet()) {
            var track = entry.getValue();
            if (!track.active) continue;
            var player = level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player == null || player.serverLevel() != level) continue;
            active.add(player);
            if (track.authority) authority = player.getUUID();
            if (track.gpuReadyUntil >= now) gpu.add(player.getUUID());
            if (!player.isAlive() || player.isSpectator() || player.isCreative()) continue;
            track.helixAim.observe(now, player.getX(), player.getY(), player.getZ());
            if (now - track.skyTick >= 10) {
                track.sky = level.canSeeSky(player.blockPosition());
                track.skyTick = now;
            }
            targets.add(player);
        }
        targets.sort(ORDER);
        double columnRange = StormAttackKind.COLUMNS.range(count);
        double waveRange = StormAttackKind.RING.range(count);
        for (var player : targets) {
            double distance = Math.hypot(player.getX() - rt.chaseX, player.getZ() - rt.chaseZ);
            if (distance <= columnRange) columns.add(player);
            if (distance <= waveRange) {
                rings.add(player);
                if (rt.tracks.get(player.getUUID()).sky) sky.add(player);
            }
        }
    }
}
