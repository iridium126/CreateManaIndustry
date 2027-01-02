package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormRuntime.Track;
import static com.iridium126.createmanaindustry.content.allaystorm.StormAttackScheduler.*;
import java.util.ArrayList;
import java.util.UUID;
import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormCenterPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormStatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket;
import static com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager.ACTIVATE_RANGE;
import static com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager.HYSTERESIS;
import static com.iridium126.createmanaindustry.content.allaystorm.StormAttackScheduler.wavePacket;
import com.iridium126.createmanaindustry.content.allaystorm.StormAttackScheduler.Wave;

final class StormReplication {
    private StormReplication() {}

    static void broadcastFormation(ServerLevel level, StormFormationPackets.Frame frame) {
        var rt = AllayStormManager.runtime(level);
        boolean effect = frame.phase() == StormFormationPackets.LAUNCH || frame.phase() == StormFormationPackets.IMPACT;
        for (var player : level.players()) {
            var track = rt.tracks.get(player.getUUID());
            if (track != null && track.active) {
                var delivery = track.formationDelivery;
                var update = frame;
                if (frame.delta() && delivery.backlogged(frame.id())) {
                    var full = rt.structures.currentRoster(frame.identity(), frame.id());
                    if (full != null) update = full;
                }
                delivery.offer(update, part -> PacketDistributor.sendToPlayer(player, part));
            } else if (effect && player.distanceToSqr(frame.center()) <= 224 * 224) {
                PacketDistributor.sendToPlayer(player, frame);
            }
        }
    }

    static void flushFormations(ServerLevel level, StormRuntime rt) {
        var data = level.getData(CMIAttachments.STORM_DATA.get());
        var identity = StormIdentity.of(level, data);
        for (var entry : rt.tracks.entrySet()) {
            var delivery = entry.getValue().formationDelivery;
            if (!delivery.pending()) continue;
            var player = level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (!data.active || !entry.getValue().active || player == null || player.serverLevel() != level)
                delivery.clear();
            else delivery.drain(identity, part -> PacketDistributor.sendToPlayer(player, part));
        }
    }

    /** Broadcasts the continuous center + chase velocity + growth state to every active client. */
    static void sendCenter(ServerLevel level, StormRuntime rt, ServerPlayer joining) {
        AllayStormData data = rt.level.getData(CMIAttachments.STORM_DATA.get());
        if (joining == null || rt.publishedCenter == null || !rt.publishedCenter.identity().equals(StormIdentity.of(level, data)))
            rt.publishedCenter = new ClientboundStormCenterPacket(
                level.dimension().location(), StormIdentity.of(level, data).epoch(),
                rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ,
                (float) rt.chaseVX, (float) rt.chaseVZ, data.count,
                rt.level.getGameTime());
        ClientboundStormCenterPacket packet = rt.publishedCenter;
        if (joining != null) {
            PacketDistributor.sendToPlayer(joining, packet);
            return;
        }
        com.iridium126.createmanaindustry.content.allaystorm.rift.StormRiftServer.centerSample(level,packet);
        com.iridium126.createmanaindustry.content.allaystorm.lod.StormLodServer.center(level,packet);
        for (var entry : rt.tracks.entrySet()) {
            if (!entry.getValue().active)
                continue;
            ServerPlayer p = rt.level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (p != null && p.serverLevel() == rt.level)
                PacketDistributor.sendToPlayer(p, packet);
        }
    }

    /** Re-evaluates every player's activation state and the authority assignment. */
    static void scan(ServerLevel level, StormRuntime rt, AllayStormData data) {
        // players that left the level (dimension change, logout) drop their
        // track. The player lookup is GLOBAL across dimensions, so "still
        // online" is NOT enough: a cross-dimension player must be detected
        // via their current ServerLevel, or a stale track would pin authority.
        // Client level-change events clear the old local storm; no old-level
        // cleanup is sent to the new world.
        for (var it = rt.tracks.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player == null || player.serverLevel() != level) {
                Track t = entry.getValue();
                if (t.active) {
                    t.active = false;t.melee.release();t.formationDelivery.clear();
                    t.authority = false;
                }
                rt.draw.forget(entry.getKey());
                rt.interactions.remove(entry.getKey());
                it.remove();
            }
        }
        if (!data.active) {
            deactivateAll(level, rt);
            return;
        }
        double ax = data.anchor.getX() + 0.5;
        double ay = data.anchor.getY();
        double az = data.anchor.getZ() + 0.5;
        long firstJoiningOrder = rt.orderCounter;
        double activateSq = ACTIVATE_RANGE * ACTIVATE_RANGE;
        double deactivateSq = (ACTIVATE_RANGE + HYSTERESIS) * (ACTIVATE_RANGE + HYSTERESIS);
        for (ServerPlayer player : level.players()) {
            Track t = rt.tracks.get(player.getUUID());
            double distSq = player.distanceToSqr(ax, ay, az);
            double domeSq=regionalActivationDistance(rt,player);
            if (t == null || !t.active) {
                if (distSq <= activateSq || domeSq<=120*120)
                    activate(level, rt, data, player);
            } else if (distSq > deactivateSq && domeSq>(120+HYSTERESIS)*(120+HYSTERESIS)) {
                deactivate(level, rt, data, player);
            }
        }
        recomputeAuthority(rt, data);
        // Send only after election so even the second observer receives the current generation.
        if (rt.relayEnabled && firstJoiningOrder != rt.orderCounter) {
            for (var player : level.players()) {
                var track = rt.tracks.get(player.getUUID());
                if (track != null && track.active && !track.authority && track.order >= firstJoiningOrder)
                    sendPositions(rt, data, player, track, true);
            }
        }
    }

    private static double regionalActivationDistance(StormRuntime rt, ServerPlayer player) {
        double distance = Double.POSITIVE_INFINITY;
        for (Wave w : rt.waves) {
            if (w.kind == StormAttack.DOME)
                distance = Math.min(distance, AllayDome.distanceSquared(player.getX(),player.getY(),player.getZ(),
                        w.centerX,w.centerY,w.centerZ,w.radius));
            if (w.kind == StormAttack.HELIX && w.locked)
                distance = Math.min(distance, Math.pow(Math.max(0, Math.sqrt(AllayHelix.distanceSquared(w.helix,
                        player.getX(),player.getY(),player.getZ())) - w.radius * 1.6), 2));
        }
        return distance;
    }

    private static void activate(ServerLevel level, StormRuntime rt, AllayStormData data, ServerPlayer player) {
        Track t = rt.tracks.computeIfAbsent(player.getUUID(), k -> new Track());
        t.active = true;
        t.order = rt.orderCounter++;
        t.gpuReadyUntil = Long.MIN_VALUE;
        // the wave cooldown counts from activation: a freshly joined player
        // gets one assemble window before the storm's first strike at them
        if (rt.ritual != null && rt.ritual.storm().equals(StormIdentity.of(level, data))
                && level.getGameTime() == data.createdAtGameTime)
            PacketDistributor.sendToPlayer(player, rt.ritual);
        PacketDistributor.sendToPlayer(player, ClientboundStormStatePacket.ACTIVATE(
                StormIdentity.of(level, data), data.anchor, data.count, data.stormSeed,
                t.authority, rt.correctionHz(), data.dead.toByteArray(),
                data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                data.phaseStartGameTime()).withGeneration(rt.authorityGeneration));
        var outerFlights=new java.util.ArrayList<>(rt.outer.flights());
        for (var status : rt.memberTraits.values()) PacketDistributor.sendToPlayer(player, status);
        for (var restore : rt.recentRestores.values()) PacketDistributor.sendToPlayer(player, restore);
        for(int offset=0;offset<outerFlights.size();offset+=1024)PacketDistributor.sendToPlayer(player,com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.batch(level.dimension().location(),StormIdentity.of(level,data).epoch(),0,outerFlights.subList(offset,Math.min(offset+1024,outerFlights.size()))));
        for(var packet:rt.columns.snapshots()){rt.columnSnapshots.observe(packet.id(),player.getUUID());PacketDistributor.sendToPlayer(player,packet.resuming());PacketDistributor.sendToPlayer(player,new StormAttackCompletedPacket(packet.dimension(),packet.epoch(),packet.id(),rt.columns.completed(packet.id())));}
        var rings=rt.rings.snapshot(StormIdentity.of(level,data),level.getGameTime());
        if(rings!=null)PacketDistributor.sendToPlayer(player,rings);
        t.formationDelivery.clear();
        rt.warehouse(data).appearances(StormIdentity.of(level, data), true,
                packet -> PacketDistributor.sendToPlayer(player, packet));
        rt.structures.snapshot(StormIdentity.of(level,data),
                frame -> t.formationDelivery.offer(frame, part -> PacketDistributor.sendToPlayer(player,part)));
        // seed the joining client's center stream immediately — without this
        // its interpolation would sit at the (block-quantized) ACTIVATE anchor
        // for up to one interval while the typhoon drifts on
        // Reuse the canonical sample: joining after grow() must not publish another count at the same tick.
        sendCenter(level, rt, player);
        t.observer.reset();
        for(Wave w:rt.waves){ServerPlayer target=level.getServer().getPlayerList().getPlayer(w.target);if(target!=null||w.kind==StormAttack.DOME||StormAttack.isMajor(w.kind)&&w.locked){PacketDistributor.sendToPlayer(player,wavePacket(w,StormAttack.EVENT_START,true,target==null?-1:target.getId()));}}
    }

    private static void deactivate(ServerLevel level, StormRuntime rt, AllayStormData data, ServerPlayer player) {
        Track t = rt.tracks.get(player.getUUID());
        if (t == null || !t.active)
            return;
        t.active = false;t.melee.release();t.formationDelivery.clear();
        t.authority = false;
        rt.interactions.remove(player.getUUID());
        PacketDistributor.sendToPlayer(player, ClientboundStormStatePacket.DEACTIVATE(StormIdentity.of(level, data)));
    }

    static void deactivateAll(ServerLevel level, StormRuntime rt) {
        for (var entry : rt.tracks.entrySet()) {
            Track t = entry.getValue();
            if (!t.active)
                continue;
            t.active = false;t.melee.release();t.formationDelivery.clear();
            t.authority = false;
            ServerPlayer player = rt.level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player != null && player.serverLevel() == rt.level)
                PacketDistributor.sendToPlayer(player, ClientboundStormStatePacket.DEACTIVATE(
                        StormIdentity.of(level, level.getData(CMIAttachments.STORM_DATA.get()))));
        }
    }

    /** Authority = earliest-activated still-active client; UPDATE packets flip the bit on change. */
    static void recomputeAuthority(StormRuntime rt, AllayStormData data) {
        UUID earliest = null;
        long best = Long.MAX_VALUE;
        int observers = 0;
        for (var entry : rt.tracks.entrySet()) {
            Track t = entry.getValue();
            if (t.active) observers++;
            if (t.active && t.order < best) {
                best = t.order;
                earliest = entry.getKey();
            }
        }
        var previousSource = rt.positionSource;
        long previousGeneration = rt.authorityGeneration;
        rt.interactions.authority(earliest);
        boolean changed = !java.util.Objects.equals(earliest, rt.positionSource)
                || rt.relayEnabled != (observers > 1);
        if (changed) {
            rt.positionSource = earliest;
            rt.relayEnabled = observers > 1;
            rt.authorityGeneration++;
        }
        for (var entry : rt.tracks.entrySet()) {
            Track t = entry.getValue();
            if (!t.active) {
                t.authority = false;
                continue;
            }
            boolean should = entry.getKey().equals(earliest);
            if (changed || t.authority != should) {
                t.positions.reset();
                t.observer.reset();
                t.authority = should;
                ServerPlayer player = rt.level.getServer().getPlayerList().getPlayer(entry.getKey());
                if (player != null && player.serverLevel() == rt.level) {
                    PacketDistributor.sendToPlayer(player, ClientboundStormStatePacket.UPDATE(
                            StormIdentity.of(rt.level, data), data.anchor, data.count, data.stormSeed,
                            should, rt.correctionHz(),
                            data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                            data.phaseStartGameTime()).withGeneration(rt.authorityGeneration));
                    if (should && previousSource != null && !previousSource.equals(earliest)) {
                        for (var frame : rt.relay.recover(StormIdentity.of(rt.level, data), previousGeneration,
                                rt.authorityGeneration, player.getEyePosition(), rt.members.mask(), data.dead,
                                rt.level.getGameTime())) PacketDistributor.sendToPlayer(player, frame);
                    }
                }
            }
        }
        if (changed) rt.relay.clear();
    }
    static void sendPositions(StormRuntime rt, AllayStormData data, ServerPlayer player, Track track, boolean joining) {
        var id = StormIdentity.of(rt.level, data);
        long now = rt.level.getGameTime();
        var eye = player.getEyePosition();
        if (joining) {
            var frames = rt.relay.recover(id, rt.authorityGeneration, rt.authorityGeneration,
                    eye, rt.members.mask(), data.dead, now);
            if (!frames.isEmpty()) {
                for (var frame : frames) PacketDistributor.sendToPlayer(player, frame);
                return;
            }
        }
        var packet = rt.relay.select(track.observer, eye, rt.members.mask(), data.dead, id, rt.authorityGeneration, now, joining);
        if (joining && packet == null) {
            var seed = rt.interactions.visualSeed(id, rt.positionSource, eye, now);
            var origin = new com.iridium126.createmanaindustry.content.allaystorm.network.StormPositionFrame(
                    rt.authorityGeneration, new Vec3(rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ));
            packet = rt.relay.seed(seed, id, origin, data.dead);
        }
        if (packet != null) PacketDistributor.sendToPlayer(player, packet);
    }
    static void broadcast(ServerLevel level, AllayStormData data, boolean updateOnly) {
        StormRuntime rt = AllayStormManager.runtime(level);
        for (var entry : rt.tracks.entrySet()) {
            Track t = entry.getValue();
            if (!t.active)
                continue;
            ServerPlayer player = rt.level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player == null || player.serverLevel() != rt.level)
                continue;
            if (updateOnly) {
                PacketDistributor.sendToPlayer(player, ClientboundStormStatePacket.UPDATE(
                        StormIdentity.of(level, data), data.anchor, data.count, data.stormSeed,
                        t.authority, rt.correctionHz(),
                        data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                        data.phaseStartGameTime()).withGeneration(rt.authorityGeneration));
            } else {
                PacketDistributor.sendToPlayer(player, ClientboundStormStatePacket.ACTIVATE(
                        StormIdentity.of(level, data), data.anchor, data.count, data.stormSeed,
                        t.authority, rt.correctionHz(), data.dead.toByteArray(),
                        data.creationRadius, data.finalRadius, (float) data.growthPerSecond,
                        data.phaseStartGameTime()).withGeneration(rt.authorityGeneration));
            }
        }
    }
}
