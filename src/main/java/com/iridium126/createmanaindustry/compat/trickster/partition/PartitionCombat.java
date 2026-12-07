package com.iridium126.createmanaindustry.compat.trickster.partition;

import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Impact;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Kind;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/** Authoritative attack rejection and bounded, observer-local visual feedback. */
public final class PartitionCombat {
    private static final double OBSERVER_RANGE_SQUARED = 96 * 96;
    private static final Map<ServerLevel, ArrayList<Impact>> PENDING = new IdentityHashMap<>();

    private PartitionCombat() {}

    static void register() {
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, PartitionCombat::explosion);
    }

    public static boolean melee(Entity attacker, Entity target) {
        if (!(attacker.level() instanceof ServerLevel level) || !PartitionManager.active(level)) return false;
        return melee(level, attacker.getEyePosition(), target.getBoundingBox().getCenter());
    }

    public static boolean melee(ServerLevel level, Vec3 from, Vec3 to) {
        var hit = PartitionManager.firstHit(level, from, to);
        if (hit == null) return false;
        impact(level, hit, Kind.MELEE);
        return true;
    }

    private static void explosion(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !PartitionManager.active(level)) return;
        var explosion = event.getExplosion();
        Vec3 center = explosion.center();
        double radius = explosion.radius() * 2.0;
        event.getAffectedEntities().removeIf(entity -> {
            if (entity.ignoreExplosion(explosion) || entity.distanceToSqr(center) > radius * radius) return false;
            return blast(level, center, entity);
        });
    }

    public static boolean blast(Level level, Vec3 center, Entity target) {
        if (!(level instanceof ServerLevel server) || !PartitionManager.active(level)) return false;
        var hit = PartitionManager.firstHit(level, center, target.getBoundingBox().getCenter());
        if (hit == null) return false;
        impact(server, hit, Kind.BLAST);
        return true;
    }

    public static void impact(ServerLevel level, PartitionHit hit, Kind kind) {
        var events = PENDING.computeIfAbsent(level, ignored -> new ArrayList<>());
        for (int i = 0; i < events.size(); i++) {
            var old = events.get(i);
            if (old.face() == hit.face() && old.field().equals(hit.field())
                    && old.point().distanceToSqr(hit.point()) <= 1) {
                if (kind.intensity > old.kind().intensity)
                    events.set(i, new Impact(hit.field(), hit.face(), hit.point(), kind));
                return;
            }
        }
        if (events.size() < ClientboundPartitionImpactPacket.LIMIT)
            events.add(new Impact(hit.field(), hit.face(), hit.point(), kind));
    }

    static void flush(MinecraftServer server) {
        if (PENDING.isEmpty()) return;
        var iterator = PENDING.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var level = entry.getKey();
            if (level.getServer() != server) continue;
            for (var player : level.players()) {
                if (!player.connection.hasChannel(ClientboundPartitionImpactPacket.TYPE)) continue;
                ArrayList<Impact> nearby = null;
                for (var impact : entry.getValue()) {
                    if (player.distanceToSqr(impact.point()) > OBSERVER_RANGE_SQUARED) continue;
                    if (nearby == null) nearby = new ArrayList<>();
                    nearby.add(impact);
                }
                if (nearby != null) PacketDistributor.sendToPlayer(player,
                        new ClientboundPartitionImpactPacket(level.dimension().location(), level.getGameTime(), nearby));
            }
            iterator.remove();
        }
    }

    static void stopped(MinecraftServer server) {
        PENDING.keySet().removeIf(level -> level.getServer() == server);
    }
}
