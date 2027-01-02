package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormRuntime.Track;
import com.iridium126.createmanaindustry.content.allaystorm.StormRuntime.CompletionKey;
import static com.iridium126.createmanaindustry.content.allaystorm.StormAttackScheduler.*;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormWaveUpdate;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormRingReadyPacket;

import java.util.BitSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.CMIBlocks;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlockItem;
import com.iridium126.createmanaindustry.content.burner.BurnerCaptures;
import com.iridium126.createmanaindustry.infrastructure.advancement.CMIAdvancementTriggers;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormCenterPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormDamagePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormStatePacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormHitPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormPositionsPacket;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager;
import com.iridium126.createmanaindustry.content.allaystorm.network.ServerboundStormWaveContactPacket;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.LightLayer;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Server-side Allay Storm authority: activation gating, authority-client
 * election, hit processing, HP regen and position relaying. Per level (one
 * storm per dimension, matching the client engine's single-storm design).
 * <p>
 * The server never simulates member positions — it owns exactly what must be
 * durable and consistent (definition, death set, HP) and treats positions as
 * client-side GPU state:
 * <ul>
 *   <li><b>Activation</b> (per-player, hysteresis): only players within
 *       {@link #ACTIVATE_RANGE} of the anchor run the 131k-member simulation
 *       — the client engine has no simulation distance culling, so "who is
 *       active" IS the performance lever. Same-dimension distant players cost
 *       nothing. The ACTIVATE packet doubles as the join / dimension-change /
 *       re-enter-range resync (parameters + seed + dead bitmap).</li>
 *   <li><b>Authority</b>: the EARLIEST still-active client. It runs the
 *       position-snapshot readback at the configured Hz; the server relays
 *       its snapshots to the other active clients (coarse sanity check only
 *       — it cannot validate what it cannot compute; documented trust
 *       surface). Handoff on disconnect / range exit is seamless: the new
 *       authority's local state becomes the reference and the others ease
 *       toward it through the same soft correction layer.</li>
 *   <li><b>Hits</b>: reported by the attacking client (the server cannot
 *       detect hits against GPU state). Rate-limited per player, combat values are
 *       calculated from server weapon/cooldown state, dead members and remote players are
 *       ignored; death is decided HERE and only here, then broadcast with
 *       the death bit to every active player including the attacker.</li>
 *   <li><b>Regen</b>: vanilla 2 HP/s over the sparse damaged-alive table
 *       (iterating only damaged members; a full-HP boss costs nothing).</li>
 *   <li><b>Chase</b>: the anchor is not static — the center pursues the
 *       player with the most usable media (resampled every 10 s) at
 *       {@link #CHASE_SPEED}, altitude
 *       pinned to {@code ServerConfig.stormChaseY} (a sky storm). The center
 *       integrates as DOUBLES in the per-level runtime (no block staircase);
 *       {@code data.anchor} stays in sync as its containing block for
 *       persistence, activation scanning and the hit reach check. Clients see
 *       the center through {@link ClientboundStormCenterPacket} snapshots
 *       every {@link #CENTER_INTERVAL_TICKS} (plus one on activation) and lerp
 *       the last two one interval behind — a stream-derivable, continuous
 *       center that is identical on every client, at half the packet rate the
 *       old per-step UPDATE broadcast produced. Being server-owned, the chased
 *       center is the shape-consistency anchor of the typhoon home points.</li>
 * </ul>
 */
@EventBusSubscriber(modid = CreateManaIndustry.MODID)
public final class AllayStormManager {

    /**
     * Activation radius in blocks: default client fade end (96 + 24 ramp =
     * 120) plus the maximum storm extent (radius 64 · 1.15 fringe ≈ 74).
     * Deliberately a server constant — the fade distance is a CLIENT config
     * the server cannot read.
     */
    public static final double ACTIVATE_RANGE = 196.0;
    /** Hysteresis margin past {@link #ACTIVATE_RANGE} before deactivating. */
    public static final double HYSTERESIS = 64.0;

    static final int SCAN_INTERVAL_TICKS = 20;
    /** Horizontal chase speed, blocks/s. */
    public static final double CHASE_SPEED = 2.0;
    /** Center-snapshot broadcast cadence in ticks (1 Hz; clients lerp one interval behind). */
    public static final int CENTER_INTERVAL_TICKS = 20;
    /** Coarse sanity bound for relayed positions (blocks from the anchor). */
    private static final float RELAY_BOUND = 320.0f;
    /** Coarse sanity bound for relayed velocities (b/s). */
    private static final float RELAY_VEL_BOUND = 32.0f;

    // ---- major attacks (the storm's offense; see docs/allay-storm-ai.md) -----

    /** Concurrent major-attack ceiling (the GPU wave-uniform array is sized to this). */
    public static final int MAX_WAVES = 4;
    /**
     * Attack sword tier from the configured per-contact damage
     * ({@code ServerConfig.stormWaveDamage}): the squad's carried sword reads
     * as a damage gauge. Hardcoded thresholds in the
     * {@code EmitterSpec.HeldItem} id order (the same byte the wave packet
     * ships and the client's UV table indexes); a mid-storm config change
     * applies at the NEXT launch — in-flight waves keep the tier frozen with
     * their schedule, so no retroactive visual switch ever exists.
     */
    public static int swordTier(float damage) {
        if (damage >= 10.0f)
            return 6; // netherite
        if (damage >= 7.0f)
            return 5; // diamond (the 7.0 default)
        if (damage >= 5.0f)
            return 4; // iron
        if (damage >= 4.0f)
            return 3; // golden
        if (damage >= 3.0f)
            return 2; // stone
        return 1;     // wooden
    }

    // ---- per-level runtime ---------------------------------------------------

    private static final Map<ResourceKey<Level>, StormRuntime> RUNTIMES = new HashMap<>();

    private AllayStormManager() {
    }

    // ---- events ------------------------------------------------------------

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (level.hasData(CMIAttachments.STORM_DATA.get())) {
            var rt = runtime(level);
            flushCompletions(level, rt);
            tick(level);
            StormReplication.flushFormations(level, rt);
        }
        if (level.getGameTime() % 20 == 0) StormMaterialization.get(level).tick(level);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        StormBlast.drain(event.getServer()).forEach((level, cleared) -> {
            if (cleared.isEmpty()) return;
            var rt = RUNTIMES.get(level.dimension());
            if (rt == null || rt.level != level) return;
            var data = level.getData(CMIAttachments.STORM_DATA.get());
            if (!data.active) return;
            rt.rings.sendBlasts(StormIdentity.of(level, data), cleared, packet -> {
                for (var player : level.players()) {
                    var track = rt.tracks.get(player.getUUID());
                    if (track != null && track.active) PacketDistributor.sendToPlayer(player, packet);
                }
            });
        });
    }

    public static void navigationTerrainChanged(ServerLevel level, BlockPos pos) {
        StormBlast.terrainChanged(level, pos);
        StormRuntime runtime = RUNTIMES.get(level.dimension());
        if (runtime == null) return;
        runtime.rings.navigationChanged(pos);
        runtime.structures.terrainChanged(pos);
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            StormRuntime runtime = RUNTIMES.remove(level.dimension());
            if (runtime != null) {
                runtime.structures.unload();
                runtime.rings.clear();
                runtime.terrain.clear();
            }
            StormBlast.unload(level);
        }
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        for (StormRuntime runtime : RUNTIMES.values()) {
            runtime.rings.clear();
            runtime.terrain.clear();
        }
        RUNTIMES.clear();
        StormStructureController.stop(event.getServer());
        StormBlast.stop(event.getServer());
    }

    // ---- tick ----------------------------------------------------------------

    private static void tick(ServerLevel level) {
        AllayStormData data = level.getData(CMIAttachments.STORM_DATA.get());
        StormRuntime rt = runtime(level);
        if (!data.active) {
            rt.relay.clear();
            rt.interactions.reset(null);
            rt.spellMembers.clear();
            rt.memberTraits.clear();
            rt.recentRestores.clear();
            rt.structures.tick(data, Vec3.ZERO, List.of(), Set.of(), rt.members, (member, point, margin) -> {},
                    rt.rings, () -> nextAttackId(rt), frame -> StormReplication.broadcastFormation(level, frame));
            com.iridium126.createmanaindustry.content.allaystorm.rift.StormRiftServer.stop(level);
            com.iridium126.createmanaindustry.content.allaystorm.lod.StormLodServer.stop(level);
            rt.clearAttacks();
            if (rt.tracks.values().stream().anyMatch(t -> t.active))
                StormReplication.deactivateAll(level, rt);
            return;
        }
        rt.structures.inventory = rt.warehouse(data); // Restore cargo exclusions before any attack can recruit.
        rt.interactions.reset(StormIdentity.of(level, data));
        if (data.readyToDisperse()) {
            disperse(level, rt, data);
            return;
        }
        rt.disperseAt = Long.MIN_VALUE;
        rt.dispersalPositions.clear();
        if (rt.ritual != null && level.getGameTime() > data.createdAtGameTime) rt.ritual = null;
        StormPopulation.regen(level, rt, data);
        StormPopulation.chase(level, rt, data);
        StormPopulation.grow(level, rt, data);
        if (data.readyToDisperse()) {
            disperse(level, rt, data);
            return;
        }
        var stormCenter = new Vec3(rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ);
        if (level.getGameTime() % 10 == 0) checkStormSpyglass(level, stormCenter);
        rt.structures.resumeFlights(data, stormCenter,
                rt.members, () -> nextAttackId(rt), frame -> StormReplication.broadcastFormation(level, frame),
                (member, point, margin) -> offerOrReturn(rt,data,level.getGameTime(),member,point,margin));
        rt.warehouse.tick();
        rt.outer.configure(data.count,data.finalCount,data.aliveCount(),data.growthPerSecond);
        var batch=rt.outer.tick(member->member<data.count&&!data.dead.get(member),rt.members,rt.chaseX,ServerConfig.stormChaseY,rt.chaseZ,AllayStormData.vortexRadius(data.count));
        if(!batch.isEmpty())broadcastOuter(level,rt,com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.batch(level.dimension().location(),StormIdentity.of(level,data).epoch(),0,batch));
        com.iridium126.createmanaindustry.content.allaystorm.rift.StormRiftServer.tick(level,data,rt.chaseX,rt.chaseZ);
        rt.observers.collect(rt, data.count);
        var columnPlayers = rt.observers.active;
        var gpuClients = rt.observers.gpu;
        var activeObservers = rt.structures.observers(columnPlayers);
        rt.structures.navigation = rt.navigation;
        rt.structures.terrain = rt.terrain;
        rt.rings.inventory = rt.warehouse;
        rt.rings.collecting = !activeObservers.isEmpty() && rt.structures.available();
        tickColumnSnapshots(level,rt,data,columnPlayers);
        long interactionTick = level.getGameTime();
        rt.interactions.active(gpuClients, rt.observers.authority);
        if (!rt.recentRestores.isEmpty()) rt.recentRestores.values().removeIf(command -> interactionTick - command.tick() > 40);
        tickSpellMembers(level, rt, data);
        if (rt.interactions.due(interactionTick)) {
            for (var player : columnPlayers) {
                if (!gpuClients.contains(player.getUUID()) || !player.isAlive() || player.isSpectator()) continue;
                rt.interactions.warmPlayer(player.getUUID(), new AABB(player.position(), player.position()).inflate(32));
            }
        }
        rt.interactions.dispatch(level.getGameTime(), (id, request) -> {
            var player = level.getServer().getPlayerList().getPlayer(id);
            if (player != null && player.serverLevel() == level) PacketDistributor.sendToPlayer(player, request);
        });
        StormAttackScheduler.tick(level, rt, data, stormCenter, activeObservers);
        if (rt.warehouse.hasChanges()) rt.warehouse.appearances(StormIdentity.of(level, data), false,
                packet -> {
                    for (var player : columnPlayers) PacketDistributor.sendToPlayer(player, packet);
                });
        if (++rt.scanCounter >= SCAN_INTERVAL_TICKS) {
            rt.scanCounter = 0;
            StormReplication.scan(level, rt, data);
        }
        rt.terrain.submit();
    }


    public static void ringReady(ServerboundStormRingReadyPacket packet,IPayloadContext ctx) {
        if(!(ctx.player() instanceof ServerPlayer player))return;
        var level=player.serverLevel();
        var data=level.getData(CMIAttachments.STORM_DATA.get());
        var rt=runtime(level);
        var track=rt.tracks.get(player.getUUID());
        long now=level.getGameTime();
        if(!data.active||track==null||!track.active||!track.authority||!StormIdentity.of(level,data).equals(packet.identity())
                ||packet.tick()<now-20||packet.tick()>now)return;
        rt.rings.ready(packet.tick(),packet.phase(),packet.ids());
    }

    private static void checkStormSpyglass(ServerLevel level, Vec3 center) {
        for (var player : level.players()) {
            if (!player.isUsingItem() || !player.getUseItem().is(Items.SPYGLASS)) continue;
            Vec3 toCenter = center.subtract(player.getEyePosition());
            if (toCenter.lengthSqr() < 4.0) continue;
            if (player.getViewVector(1.0f).dot(toCenter.normalize()) >= 0.98) {
                CMIAdvancementTriggers.STORM_SPYGLASS.get().trigger(player);
            }
        }
    }


    public static void geodeReady(StormFormationPackets.Ready packet, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        var level = player.serverLevel();
        var data = level.getData(CMIAttachments.STORM_DATA.get());
        var rt = runtime(level);
        var track = rt.tracks.get(player.getUUID());
        if (data.active && track != null && track.active
                && StormIdentity.of(level, data).equals(packet.identity())) rt.structures.ready(player.getUUID(), packet.arrivals());
    }


    public static boolean fullObserver(ServerLevel level,java.util.UUID id){var t=runtime(level).tracks.get(id);return t!=null&&t.active;}


    @SubscribeEvent
    public static void interactionSourceLeft(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) removeInteractionSource(player.serverLevel(), player.getUUID());
    }

    @SubscribeEvent
    public static void interactionSourceChangedDimension(net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            var previous = player.getServer().getLevel(event.getFrom());
            if (previous != null) removeInteractionSource(previous, player.getUUID());
        }
    }

    private static void removeInteractionSource(ServerLevel level, UUID id) {
        var rt = RUNTIMES.get(level.dimension());
        if (rt == null) return;
        rt.interactions.remove(id);
        var track = rt.tracks.remove(id);
        if (track != null) track.melee.release();
        rt.draw.forget(id);
        var data = interactionData(level);
        if (data != null) StormReplication.recomputeAuthority(rt, data);
    }

    // ---- packet handling ------------------------------------------------------

    /** Consumes a GPU candidate; all combat values come from the server. */
    public static void handleHit(ServerboundStormHitPacket packet, IPayloadContext ctx) {
        if (!(ctx.player() instanceof ServerPlayer player)) return;
        ServerLevel level = player.serverLevel();
        if (!level.hasData(CMIAttachments.STORM_DATA.get())) return;
        AllayStormData data = level.getData(CMIAttachments.STORM_DATA.get());
        if (data.readyToDisperse()) return;
        StormRuntime rt = runtime(level);
        Track track = rt.tracks.get(player.getUUID());
        if (track == null || !track.active) return;
        var result = StormMelee.attack(player, data, StormIdentity.of(level, data), packet, track.melee);
        if (result == null) return;
        level.setData(CMIAttachments.STORM_DATA.get(), data);
        Vec3 hit = packet.contact();
        level.playSound(null, hit.x, hit.y, hit.z, result.died() ? SoundEvents.ALLAY_DEATH : SoundEvents.ALLAY_HURT,
                SoundSource.NEUTRAL, 1, 1);
        level.playSound(null, player.getX(), player.getY(), player.getZ(), result.attackSound(), SoundSource.PLAYERS, 1, 1);
        if (result.died()) CMIAdvancementTriggers.STORM_MEMBER_KILLED.get().trigger(player);
        if (result.kbX() != 0 || result.kbZ() != 0)
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(player));
        publishMemberDamage(level, rt, packet.identity(), packet.memberIdx(), result.damage(),
                result.kbX(), result.kbZ(), result.light(), result.died(), player.getId(),
                result.crit(), result.magic(), result.hearts(), hit);
    }

    static float applyMemberDamage(AllayStormData data, int member, float damage) {
        float before = data.hpOf(member);
        float after = before - damage;
        if (after <= 0) {
            data.dead.set(member);
            data.hp.remove(member);
        } else {
            data.hp.put(member, after);
        }
        return Math.min(before, damage);
    }

    private static void publishMemberDamage(ServerLevel level, StormRuntime rt, StormIdentity identity, int member,
            float damage, float kbX, float kbZ, float light, boolean died, int attackerId,
            boolean crit, boolean magic, int hearts, Vec3 hit) {
        rt.relay.invalidate(member);
        var packet = new ClientboundStormDamagePacket(member, damage, kbX, kbZ, light, died, attackerId,
                crit, magic, hearts, hit.x, hit.y, hit.z, identity.dimension(), identity.epoch());
        for (var player : level.players()) {
            var track = rt.tracks.get(player.getUUID());
            if (track != null && track.active) PacketDistributor.sendToPlayer(player, packet);
        }
        if (died) {
            rt.interactions.death(member);
            retireDeadMember(level, rt, member, hit);
        }
    }

    private static AllayStormData interactionData(ServerLevel level) {
        if (!level.hasData(CMIAttachments.STORM_DATA.get())) return null;
        var data = level.getData(CMIAttachments.STORM_DATA.get());
        return data.active ? data : null;
    }

    private static boolean live(AllayStormData data, int member) {
        return member >= 0 && member < data.count && !data.dead.get(member);
    }

    static boolean live(ServerLevel level, StormInteractionSamples.Member member) {
        var data = interactionData(level);
        return data != null && !data.readyToDisperse() && live(data, member.index())
                && member.storm().equals(StormIdentity.of(level, data));
    }

    static StormInteractionSamples interactionSamples(ServerLevel level) { return runtime(level).interactions; }

    static List<StormInteractionPackets.Sample> interactionQuery(ServerLevel level, UUID source, AABB bounds, int priority) {
        var data = interactionData(level);
        if (data == null) return List.of();
        var samples = interactionSamples(level);
        samples.reset(StormIdentity.of(level, data));
        samples.demand(source, bounds, priority);
        return samples.query(source, bounds, level.getGameTime());
    }

    static void interactionDemand(ServerLevel level, UUID source, AABB bounds, int priority) {
        var data = interactionData(level);
        if (data != null) runtime(level).interactions.demand(source, bounds, priority);
    }

    public static void interactionClientActive(ServerPlayer player, StormIdentity identity) {
        var level = player.serverLevel();
        var data = interactionData(level);
        if (data == null || !identity.equals(StormIdentity.of(level, data))) return;
        var rt = runtime(level);
        var track = rt.tracks.get(player.getUUID());
        if (track == null || !track.active) return;
        track.gpuReadyUntil = level.getGameTime() + 40;
        rt.interactions.add(player.getUUID());
    }

    public static void acceptInteractionSamples(ServerPlayer player, StormInteractionPackets.Samples response) {
        var level = player.serverLevel();
        var data = interactionData(level);
        if (data == null || !response.storm().equals(StormIdentity.of(level, data))) return;
        var runtime = runtime(level);
        var track = runtime.tracks.get(player.getUUID());
        if (track != null && track.active && track.gpuReadyUntil >= level.getGameTime())
            runtime.interactions.accept(player.getUUID(), response, level.getGameTime(), member -> live(data, member));
    }

    static StormMemberProxy interactionProxy(ServerLevel level, StormInteractionPackets.Sample sample, boolean combat) {
        var data = interactionData(level);
        if (data == null || data.readyToDisperse() || !live(data, sample.member())) return null;
        var member = new StormInteractionSamples.Member(StormIdentity.of(level, data), sample.member());
        var proxy = runtime(level).spellMembers.get(sample.member());
        if (proxy != null && !proxy.member().equals(member)) {
            runtime(level).spellMembers.remove(sample.member());
            proxy = null;
        }
        if (proxy == null) {
            proxy = new StormMemberProxy(level, member, sample, data.hpOf(sample.member()), combat);
            var saved = data.spellState.get(sample.member());
            if (saved == null) return proxy;
            proxy.load(stripBrainswept(saved));
            runtime(level).spellMembers.put(sample.member(), proxy);
        }
        proxy.updateSample(sample, data.hpOf(sample.member()), combat);
        return proxy;
    }

    static StormMemberProxy resolveInteractionMember(ServerLevel level, UUID source, UUID id) {
        return resolveInteractionMember(level, source, id, StormInteractionSamples.EXACT);
    }

    public static boolean captureWithBurner(ServerPlayer player, StormInteractionPackets.Capture request) {
        var level = player.serverLevel();
        var data = interactionData(level);
        var stack = player.getItemInHand(request.hand());
        if (data == null || data.readyToDisperse() || !player.isAlive() || player.isSpectator()
                || !request.storm().equals(StormIdentity.of(level, data)) || !live(data, request.member())
                || !stack.is(CMIBlocks.EMPTY_ALLAY_BURNER.get())
                || !(stack.getItem() instanceof AllayBurnerBlockItem burner)) return false;
        var rt = runtime(level);
        var samples = rt.interactions;
        var id = player.getUUID();
        var start = player.getEyePosition();
        double reach = player.entityInteractionRange();
        var end = start.add(player.getLookAngle().scale(reach));
        var search = new AABB(start, end).inflate(1);
        samples.demand(id, search, StormInteractionSamples.EXACT);
        samples.demand(id, request.member(), StormInteractionSamples.EXACT);
        var sample = samples.get(id, request.member(), level.getGameTime());
        if (sample == null) return false;
        var proxy = interactionProxy(level, sample, false);
        if (proxy == null) return false;
        var bounds = proxy.getBoundingBox().inflate(proxy.getPickRadius());
        var hit = bounds.contains(start) ? start : bounds.clip(start, end).orElse(null);
        if (hit == null) return false;
        double distance = start.distanceToSqr(hit);
        var clip = level.clip(new ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
        if (clip.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK
                && start.distanceToSqr(clip.getLocation()) <= distance) return false;
        var real = ProjectileUtil.getEntityHitResult(player, start, end, search,
                entity -> entity.isPickable() && !entity.isSpectator(), reach * reach);
        if (real != null && start.distanceToSqr(real.getLocation()) <= distance) return false;
        if (!samples.beginConsumption(request.member())) return false;
        try {
            var state = proxy.capturedState();
            var original = data.originalAllays.getOrDefault(request.member(), proxy.getUUID());
            if (!removeInteractionMember(proxy, false)) return false;
            var filled = CMIBlocks.ALLAY_BURNER.asStack();
            BurnerCaptures.attach(filled, BurnerCaptures.get(level).add(original, state));
            burner.giveBurnerItemTo(player, stack, request.hand(), filled);
            burner.spawnCaptureEffects(level, sample.position());
            return true;
        } finally {
            samples.endConsumption(request.member());
        }
    }

    static StormMemberProxy resolveInteractionMember(ServerLevel level, UUID source, UUID id, int priority) {
        var member = interactionMember(level, id);
        if (member == null) return null;
        var rt = runtime(level);
        rt.interactions.demand(source, member.index(), priority);
        var sample = rt.interactions.get(source, member.index(), level.getGameTime());
        if (sample == null) return null;
        var proxy = interactionProxy(level, sample, false);
        proxy.rememberSource(source);
        return proxy;
    }

    static StormMemberProxy resolveSpellMember(ServerLevel level, UUID source, UUID id) {
        var member = interactionMember(level, id);
        if (member == null) return null;
        var rt = runtime(level);
        rt.interactions.reset(member.storm());
        long now = level.getGameTime();
        var sample = rt.interactions.get(source, member.index(), now);
        if (sample == null) {
            var data = level.getData(CMIAttachments.STORM_DATA.get());
            boolean chased = Double.isFinite(rt.chaseX) && Double.isFinite(rt.chaseZ)
                    && Math.floor(rt.chaseX) == data.anchor.getX() && Math.floor(rt.chaseZ) == data.anchor.getZ();
            var center = chased
                    ? new Vec3(rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ)
                    : new Vec3(data.anchor.getX() + .5, ServerConfig.stormChaseY, data.anchor.getZ() + .5);
            var drift = chased ? new Vec3(rt.chaseVX / 20, 0, rt.chaseVZ / 20) : Vec3.ZERO;
            var position = StormNearbyRoster.home(data, member.index(), now, center);
            var next = StormNearbyRoster.home(data, member.index(), now + 1, center.add(drift));
            sample = new StormInteractionPackets.Sample(member.index(), position, next.subtract(position).scale(20));
        }
        var proxy = interactionProxy(level, sample, false);
        if (proxy != null) proxy.rememberSource(source);
        return proxy;
    }

    static StormInteractionSamples.Member interactionMember(ServerLevel level, UUID id) {
        var data = interactionData(level);
        if (data == null || data.readyToDisperse()) return null;
        var member = StormInteractionSamples.Member.decode(StormIdentity.of(level, data), id);
        return member != null && live(data, member.index()) ? member : null;
    }

    static void interactionDamage(StormMemberProxy proxy, float damage, DamageSource source) {
        interactionDamage(proxy, damage, source, true);
    }

    private static void interactionDamage(StormMemberProxy proxy, float damage, DamageSource source, boolean reactions) {
        if (!(damage > 0) || !Float.isFinite(damage)) return;
        var level = (ServerLevel) proxy.level();
        var member = proxy.member();
        if (!live(level, member)) return;
        var data = level.getData(CMIAttachments.STORM_DATA.get());
        float dealt = applyMemberDamage(data, member.index(), damage);
        level.setData(CMIAttachments.STORM_DATA.get(), data);
        var position = proxy.position();
        var block = BlockPos.containing(position);
        float light = level.getBrightness(LightLayer.BLOCK, block) + 16 * level.getBrightness(LightLayer.SKY, block);
        var attacker = source.getEntity();
        boolean died = data.dead.get(member.index());
        publishMemberDamage(level, runtime(level), member.storm(), member.index(), dealt, 0, 0, light,
                died, attacker == null ? -1 : attacker.getId(), false, false, 0, position);
        if (died && attacker instanceof ServerPlayer killer)
            CMIAdvancementTriggers.STORM_MEMBER_KILLED.get().trigger(killer);
        if (died && reactions) proxy.finishDeathReactions();
    }

    /**
     * Storm members never keep Hexcasting's brainswept flag: the storm owns their
     * minds, so a converted husk has to come back whole when the storm disperses.
     * Hexcasting stores that flag in the entity's persistent data, which
     * {@code Entity#saveWithoutId} writes under {@code NeoForgeData}.
     */
    private static net.minecraft.nbt.CompoundTag stripBrainswept(net.minecraft.nbt.CompoundTag state) {
        if (!state.contains("NeoForgeData", net.minecraft.nbt.Tag.TAG_COMPOUND)) return state;
        state.getCompound("NeoForgeData").remove(
                com.iridium126.createmanaindustry.compat.hexcasting.network.ClientboundMindReturnedPacket.BRAINSWEPT_TAG);
        return state;
    }

    static void commitSpellState(StormMemberProxy proxy, DamageSource source) {
        var level = (ServerLevel) proxy.level();
        var member = proxy.member();
        if (!live(level, member)) return;
        var data = level.getData(CMIAttachments.STORM_DATA.get());
        int index = member.index();
        float oldHealth = data.hpOf(index);
        float health = proxy.getHealth();
        if (health < oldHealth) {
            interactionDamage(proxy, oldHealth - health, source == null ? proxy.damageSources().magic() : source);
            if (!live(level, member)) return;
        } else if (health != oldHealth) {
            if (health == AllayStormData.MAX_HP) data.hp.remove(index);
            else data.hp.put(index, health);
        }
        runtime(level).spellMembers.put(index, proxy);
        data.spellState.put(index, proxy.spellState());
        level.setData(CMIAttachments.STORM_DATA.get(), data);
        syncTraits(level, proxy);
    }

    private static void syncTraits(ServerLevel level, StormMemberProxy proxy) {
        var rt = runtime(level);
        int index = proxy.member().index();
        var traits = proxy.traits();
        var previous = rt.memberTraits.get(index);
        if (traits.equals(previous == null ? StormInteractionPackets.Traits.NORMAL : previous.traits())) return;
        var packet = new StormInteractionPackets.Status(proxy.member().storm(), ++rt.traitRevision, index, traits);
        if (traits.equals(StormInteractionPackets.Traits.NORMAL)) rt.memberTraits.remove(index);
        else rt.memberTraits.put(index, packet);
        for (var player : level.players()) {
            var track = rt.tracks.get(player.getUUID());
            if (track != null && track.active) PacketDistributor.sendToPlayer(player, packet);
        }
    }

    static float interactionScale(ServerLevel level, int member) {
        var traits = runtime(level).memberTraits.get(member);
        return traits == null ? 1 : traits.traits().scale();
    }

    static boolean hasModifiedMembers(ServerLevel level) {
        var rt = RUNTIMES.get(level.dimension());
        return rt != null && !rt.memberTraits.isEmpty();
    }

    private static void tickSpellMembers(ServerLevel level, StormRuntime rt, AllayStormData data) {
        if (data.spellState.isEmpty()) return;
        long now = level.getGameTime();
        for (int index : data.spellState.keySet().toIntArray()) {
            var proxy = rt.spellMembers.get(index);
            UUID source = proxy == null ? null : proxy.stateSource();
            rt.interactions.demand(source, index, StormInteractionSamples.TRACKED);
            var sample = rt.interactions.get(source, index, now);
            if (sample != null) proxy = interactionProxy(level, sample, false);
            else if (proxy == null) {
                var pose = data.spellState.get(index).getList("Pos", net.minecraft.nbt.Tag.TAG_DOUBLE);
                if (pose.size() != 3) continue;
                proxy = interactionProxy(level, new StormInteractionPackets.Sample(index,
                        new Vec3(pose.getDouble(0), pose.getDouble(1), pose.getDouble(2)), Vec3.ZERO), false);
            }
            if (proxy != null) {
                proxy.setHealth(data.hpOf(index));
                proxy.tickMemberEffects(sample != null);
                if (proxy.memberAlive() && !proxy.hasSpellState() && !data.originalAllays.containsKey(index)) {
                    rt.spellMembers.remove(index);
                    data.spellState.remove(index);
                }
            }
        }
    }

    static StormMemberProxy meleeSpellMember(ServerLevel level, AllayStormData data, int index, Vec3 contact) {
        if (!data.spellState.containsKey(index)) return null;
        return interactionProxy(level, new StormInteractionPackets.Sample(index, contact, Vec3.ZERO), true);
    }

    static boolean consumeInteractionMember(StormMemberProxy proxy, BooleanSupplier replace) {
        var level = (ServerLevel) proxy.level();
        int member = proxy.member().index();
        var samples = interactionSamples(level);
        if (!live(level, proxy.member()) || !samples.beginConsumption(member)) return false;
        try {
            if (!replace.getAsBoolean()) return false;
            var data = level.getData(CMIAttachments.STORM_DATA.get());
            interactionDamage(proxy, data.hpOf(member), proxy.damageSources().generic(), false);
            return true;
        } finally {
            samples.endConsumption(member);
        }
    }

    static boolean moveInteractionMember(StormMemberProxy proxy, UUID source, Vec3 position, Vec3 velocity, boolean teleport) {
        var level = (ServerLevel) proxy.level();
        var member = proxy.member();
        if (!live(level, member) || !StormInteractionSamples.finite(position) || !StormInteractionSamples.finite(velocity))
            return false;
        if (teleport && !com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCollision.teleportAllowed(proxy, position))
            return false;
        var rt = runtime(level);
        if (!teleport) {
            var current = rt.interactions.get(source, member.index(), level.getGameTime());
            if (current == null) return false;
            position = current.position();
        }
        double length = velocity.length();
        if (length > 32) velocity = velocity.scale(32 / length);
        releaseInteractionMember(level, rt, member.index());
        var sample = new StormInteractionPackets.Sample(member.index(), position, velocity);
        long revision = rt.interactions.override(sample, level.getGameTime(), teleport);
        rt.interactions.demand(source, new AABB(position, position).inflate(2), StormInteractionSamples.EXACT);
        var command = new StormInteractionPackets.Motion(member.storm(), revision, level.getGameTime(), sample, teleport);
        var restore = rt.recentRestores.get(member.index());
        if (restore != null) {
            var restored = teleport ? sample : new StormInteractionPackets.Sample(member.index(), restore.sample().position(), velocity);
            rt.recentRestores.put(member.index(), new StormInteractionPackets.Motion(member.storm(), revision, restore.tick(),
                    restored, true, StormInteractionPackets.Motion.RESTORE));
        }
        broadcastInteractionMotion(level, rt, command);
        return true;
    }

    static boolean pushSpellMember(StormMemberProxy proxy, UUID source, Vec3 delta) {
        var level = (ServerLevel) proxy.level();
        var member = proxy.member();
        if (!live(level, member) || !StormInteractionSamples.finite(delta)) return false;
        var rt = runtime(level);
        long now = level.getGameTime();
        var current = rt.interactions.get(source, member.index(), now);
        if (current != null) return moveInteractionMember(proxy, source, current.position(),
                current.velocity().add(delta.scale(20)), false);

        // An impulse changes the velocity at the GPU's actual position.
        double speed = Math.hypot(Math.hypot(delta.x, delta.y), delta.z);
        // Keep conversion to the wire's float components finite. The GPU
        // applies the speed limit only after adding the impulse.
        if (speed > 50_000) delta = delta.scale(50_000 / speed);
        releaseInteractionMember(level, rt, member.index());
        long revision = rt.interactions.deactivate(member.index());
        var sample = new StormInteractionPackets.Sample(member.index(), Vec3.ZERO, delta.scale(20));
        broadcastInteractionMotion(level, rt, new StormInteractionPackets.Motion(member.storm(), revision,
                now, sample, false, StormInteractionPackets.Motion.IMPULSE));
        return true;
    }

    private static void broadcastInteractionMotion(ServerLevel level, StormRuntime rt, StormInteractionPackets.Motion command) {
        rt.relay.invalidate(command.sample().member());
        for (var player : level.players()) {
            var track = rt.tracks.get(player.getUUID());
            if (track != null && track.active) PacketDistributor.sendToPlayer(player, command);
        }
    }

    static boolean removeInteractionMember(StormMemberProxy proxy, boolean paused) {
        var level = (ServerLevel) proxy.level();
        var member = proxy.member();
        var data = interactionData(level);
        if (data == null || !live(level, member)) return false;
        var rt = runtime(level);
        int index = member.index();
        data.dead.set(index);
        data.paused.set(index, paused);
        data.hp.remove(index);
        retireDeadMember(level, rt, index, proxy.position());
        long revision = rt.interactions.deactivate(index);
        var sample = new StormInteractionPackets.Sample(index, proxy.position(), Vec3.ZERO);
        broadcastInteractionMotion(level, rt, new StormInteractionPackets.Motion(member.storm(), revision,
                level.getGameTime(), sample, false, StormInteractionPackets.Motion.REMOVE));
        level.setData(CMIAttachments.STORM_DATA.get(), data);
        return true;
    }

    static boolean pausedInteractionMember(ServerLevel level, UUID id) {
        var data = interactionData(level);
        if (data == null || data.readyToDisperse()) return false;
        var member = StormInteractionSamples.Member.decode(StormIdentity.of(level, data), id);
        return member != null && member.index() < data.count && data.paused.get(member.index());
    }

    static void finishStorageTransfer(ServerLevel level, UUID id) {
        if (!pausedInteractionMember(level, id)) return;
        var data = interactionData(level);
        var member = StormInteractionSamples.Member.decode(StormIdentity.of(level, data), id);
        data.paused.clear(member.index());
        level.setData(CMIAttachments.STORM_DATA.get(), data);
    }

    static boolean restoreInteractionMember(ServerLevel level, UUID id, Vec3 position, net.minecraft.nbt.CompoundTag state) {
        if (!pausedInteractionMember(level, id)) return false;
        var data = interactionData(level);
        var identity = StormIdentity.of(level, data);
        var member = StormInteractionSamples.Member.decode(identity, id);
        int index = member.index();
        var sample = new StormInteractionPackets.Sample(index, position, Vec3.ZERO);
        var proxy = new StormMemberProxy(level, member, sample, AllayStormData.MAX_HP, false);
        proxy.load(stripBrainswept(state.copy()));
        proxy.setPos(position);
        proxy.setDeltaMovement(Vec3.ZERO);
        if (proxy.getHealth() <= 0) return false;
        data.paused.clear(index);
        data.dead.clear(index);
        com.iridium126.createmanaindustry.content.allaystorm.lod.StormLodServer.restored(level,index);
        data.hp.put(index, proxy.getHealth());
        commitSpellState(proxy, null);
        var rt = runtime(level);
        long revision = rt.interactions.override(sample, level.getGameTime(), true);
        var restore = new StormInteractionPackets.Motion(identity, revision, level.getGameTime(), sample, true,
                StormInteractionPackets.Motion.RESTORE);
        rt.recentRestores.put(index, restore);
        broadcastInteractionMotion(level, rt, restore);
        return true;
    }

    static boolean transferInteractionMember(StormMemberProxy proxy, ServerLevel destination, Vec3 position) {
        var source = (ServerLevel) proxy.level();
        var rt = runtime(source);
        int index = proxy.member().index();
        if (!StormInteractionSamples.finite(position) || !proxy.memberAlive() || !rt.interactions.beginConsumption(index)) return false;
        try {
            var block = BlockPos.containing(position);
            if (destination.isOutsideBuildHeight(block) || !destination.hasChunkAt(block)
                    || !destination.getWorldBorder().isWithinBounds(block)) return false;
            var entity = StormMemberProxy.actualAllay(destination, proxy.getUUID(), position, proxy.capturedState());
            if (!destination.noCollision(entity, entity.getBoundingBox())) return false;
            if (!destination.addFreshEntity(entity)) return false;
            if (removeInteractionMember(proxy, false)) return true;
            entity.discard();
            return false;
        } finally {
            rt.interactions.endConsumption(index);
        }
    }


    private static void queueCompletion(StormRuntime rt, StormAttackCompletedPacket packet) {
        if (packet.ranks().length == 0) return;
        rt.pendingCompletions.computeIfAbsent(new CompletionKey(packet.epoch(), packet.id()), k -> new BitSet())
                .or(BitSet.valueOf(packet.ranks()));
    }

    // Drain before the next attack tick can retire the wave or reassign its members.
    private static void flushCompletions(ServerLevel level, StormRuntime rt) {
        if (rt.pendingCompletions.isEmpty()) return;
        var data = level.getData(CMIAttachments.STORM_DATA.get());
        long epoch = StormIdentity.of(level, data).epoch();
        for (var batch : rt.pendingCompletions.entrySet()) {
            if (!data.active || batch.getKey().epoch() != epoch) continue;
            var packet = new StormAttackCompletedPacket(level.dimension().location(), epoch,
                    batch.getKey().id(), batch.getValue().toLongArray());
            for (var entry : rt.tracks.entrySet()) if (entry.getValue().active) {
                var observer = level.getServer().getPlayerList().getPlayer(entry.getKey());
                if (observer != null && observer.serverLevel() == level) PacketDistributor.sendToPlayer(observer, packet);
            }
        }
        rt.pendingCompletions.clear();
    }

    private static void retireDeadMember(ServerLevel level, StormRuntime rt, int member, Vec3 position) {
        dropCargo(level, rt.warehouse(level.getData(CMIAttachments.STORM_DATA.get())), member, position);
        rt.spellMembers.remove(member);
        rt.memberTraits.remove(member);
        rt.recentRestores.remove(member);
        var data = level.getData(CMIAttachments.STORM_DATA.get());
        data.spellState.remove(member);
        if (!data.paused.get(member)) data.originalAllays.remove(member);
        com.iridium126.createmanaindustry.content.allaystorm.lod.StormLodServer.death(level,member);
        releaseInteractionMember(level, rt, member);
        if (!rt.nearlyDispersedAwarded && data.active && data.finalCount > 0
                && data.count == data.finalCount
                && (long) data.aliveCount() * 10L <= data.finalCount) {
            rt.nearlyDispersedAwarded = true;
            CMIAdvancementTriggers.awardAll(level, CMIAdvancementTriggers.STORM_NEARLY_DISPERSED);
        }
    }
    static void dropCargo(ServerLevel level, StormWarehouse warehouse, int member, Vec3 position) {
        var held = warehouse.retire(member);
        if (!held.isEmpty()) {
            var drop = new net.minecraft.world.entity.item.ItemEntity(level, position.x, position.y, position.z, held);
            drop.setDefaultPickUpDelay();
            level.addFreshEntity(drop);
        }
    }

    private static void releaseInteractionMember(ServerLevel level, StormRuntime rt, int member) {
        rt.returns.dead(member);
        var flight=rt.outer.dead(member,rt.members);
        if(flight!=null)broadcastOuter(level,rt,com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.batch(level.dimension().location(),StormIdentity.of(level,level.getData(CMIAttachments.STORM_DATA.get())).epoch(),1,java.util.List.of(flight)));
        for(var w:rt.waves)if(StormAttack.isMajor(w.kind)&&w.membership.get(member))for(int rank=0;rank<w.members.length;rank++)if(w.members[rank]==member&&!w.completed.get(rank)){
            w.completed.set(rank);w.membership.clear(member);rt.members.release(w.id, member);var added = new BitSet();
            added.set(rank);
            queueCompletion(rt,new StormAttackCompletedPacket(level.dimension().location(),w.epoch,w.id,added.toLongArray()));break;
        }
        rt.columns.deadMember(member,rt.members,packet->queueCompletion(rt,packet));
        rt.rings.dead(member,rt.members);
        rt.structures.dead(member,rt.members);
    }

    /** Relays an authority client's position snapshot to the other active clients. */
    public static void relayPositions(ServerboundStormPositionsPacket packet, IPayloadContext ctx) {
        if (!(ctx.player() instanceof ServerPlayer player))
            return;
        ServerLevel level = player.serverLevel();
        if (!level.hasData(CMIAttachments.STORM_DATA.get()))
            return;
        AllayStormData data = level.getData(CMIAttachments.STORM_DATA.get());
        if (!data.active)
            return;
        StormRuntime rt = runtime(level);
        Track t = rt.tracks.get(player.getUUID());
        if (t == null || !t.active || !t.authority)
            return; // only the authority feeds the stream
        long now = level.getGameTime();
        if (!rt.relayEnabled || !packet.frame().valid(rt.authorityGeneration, rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ)
                || packet.gameTime() < now - 40 || packet.gameTime() > now + 5) return;
        // coarse sanity per entry. Stride-8 layout: (memberIdx, pad,
        // relPos.xyz, vel.xyz) — the positions are offsets 2..4 (the old
        // check started at the always-zero pad slot and never looked at z),
        // and memberIdx must be a plausible member of the CURRENT population
        // (a snapshot from a just-replaced generation with a larger count
        // fails here and drops — fine, the soft layer self-heals). Any
        // violation discards the whole snapshot.
        float[] e = packet.entries();
        int stride = ServerboundStormPositionsPacket.STRIDE;
        // NaN-safe bound form ("!(x <= bound)" also rejects NaN and both
        // infinities). The wire quantization bounds every value today
        // (positions short → ±2048 blocks, velocities short → ±32 b/s), but this
        // check IS the trust boundary: it stays self-sufficient even if the
        // codec ever widens, and the velocity components were previously
        // unchecked outright.
        for (int i = 0; i + stride - 1 < e.length; i += stride) {
            if (!(e[i] >= 0f && e[i] < data.count)
                    || !(Math.abs(e[i + 2]) <= RELAY_BOUND) || !(Math.abs(e[i + 3]) <= RELAY_BOUND)
                    || !(Math.abs(e[i + 4]) <= RELAY_BOUND)
                    || !(Math.abs(e[i + 5]) <= RELAY_VEL_BOUND) || !(Math.abs(e[i + 6]) <= RELAY_VEL_BOUND)
                    || !(Math.abs(e[i + 7]) <= RELAY_VEL_BOUND))
                return;
        }
        if (!t.positions.acceptSnapshot(packet.identity(), StormIdentity.of(level, data), level.dimension().location(), packet.gameTime())) return;
        rt.relay.publish(packet);
        for (var entry : rt.tracks.entrySet()) {
            Track tr = entry.getValue();
            if (!tr.active || entry.getKey().equals(player.getUUID()))
                continue;
            ServerPlayer p = rt.level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (p != null && p.serverLevel() == rt.level)
                StormReplication.sendPositions(rt, data, p, tr, false);
        }
    }


    // ---- dive-wave contact reports ---------------------------------------------

    /**
     * Consumes {@link ServerboundStormWaveContactPacket}: the target player's
     * client self-reports a diving member's contact; the server decides the
     * damage. Validation chain (docs/allay-storm-ai.md §7): storm and wave
     * live, the sender IS the wave's target, the report sits inside the wave
     * window (shared-clock seconds, same domain the client phased its GPU
     * with), the member index is a plausible live member, the SQUAD
     * MEMBERSHIP re-derives from the float-exact shared hash chains (the GPU
     * selection and this test cannot disagree — no state was ever synced for
     * it), the per-member-per-wave dedupe (one shot per diver), and a
     * plausibility reach check (the same +8 margin as the melee reports,
     * absorbing the chased-center-vs-anchor skew). Damage routes through
     * {@code player.hurt} with the data-driven {@code storm_peck} type, so
     * vanilla i-frames/armor/absorption/totems and the hurt sound all apply
     * with zero extra code — concurrent divers cannot burst the i-frame gate.
     * <p>
     * The source is POSITION-ONLY ({@code new DamageSource(holder, contact)}):
     * {@code isDamageSourceBlocked} runs its horizontal direction check off
     * {@code getSourcePosition()} and fails unconditionally when it is null,
     * so the old entity-less source made shields unable to block a diver.
     * With the contact point as the source position, blocking, shield
     * durability, the {@code DAMAGE_BLOCKED_BY_SHIELD} stat, the SHIELD_BLOCK
     * sound broadcast and the {@code LivingShieldBlockEvent} all ride the
     * vanilla {@code hurt} pipeline for free — and its internal 0.4 knockback
     * derives from the SAME source position (the vanilla melee shape), which
     * is why the old custom {@code knockback(0.5)} is gone (it would
     * double-push now). Near-vertical centered dives keep vanilla's overhead
     * edge case: the horizontal-only check yields NaN → unblocked, by design.
     */
    public static void handleWaveContact(ServerboundStormWaveContactPacket packet, IPayloadContext ctx) {
        if (!(ctx.player() instanceof ServerPlayer player))
            return;
        ServerLevel level = player.serverLevel();
        if (!level.hasData(CMIAttachments.STORM_DATA.get()))
            return;
        AllayStormData data = level.getData(CMIAttachments.STORM_DATA.get());
        if (!data.active)
            return;
        StormRuntime rt = runtime(level);
        Track t = rt.tracks.get(player.getUUID());
        if (t == null || !t.active)
            return;
        if(!packet.dimension().equals(level.dimension().location())
                ||!validContactSample(level.getGameTime(),packet.sampleTick(),packet.sampleSec()))return;
        if(rt.columns.contact(player,data,StormIdentity.of(level,data),packet.waveId(),packet.epoch(),packet.sampleTick(),
                packet.sampleSec(),new Vec3(packet.relX(),packet.relY(),packet.relZ())))return;
        Wave w = null;
        for (Wave cand : rt.waves)
            if (cand.id == packet.waveId()) {
                w = cand;
                break;
            }
        if (w == null)
            return;
        if(packet.epoch()!=w.epoch||!player.isAlive()||player.isSpectator()||!Float.isFinite(packet.sampleSec()))return;
        if(StormAttackMembers.elapsed(packet.sampleSec(),w.lock)<0||StormAttackMembers.elapsed(packet.sampleSec(),w.end)>=0)return;
        if(!w.locked||w.membership.isEmpty()||(StormAttack.isMajor(w.kind)&&!w.gathered))return;
        Vec3 contact=new Vec3(packet.relX(),packet.relY(),packet.relZ());
        if(!Double.isFinite(contact.x)||!Double.isFinite(contact.y)||!Double.isFinite(contact.z)
                ||!w.reported.add(player.getUUID(),packet.sampleTick()))return;
        if (PartitionManager.active(level) && PartitionCombat.melee(level, contact, player.getBoundingBox().getCenter())) return;

        // position-only source: the contact point feeds isDamageSourceBlocked's
        // direction check (null source position = shield can never block) and
        // hurt's own 0.4 positional knockback — no entity, no custom push
        DamageSource source = new DamageSource(
                level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(CMIDamageTypes.STORM_PECK),
                contact);
        player.hurt(source, (float) ServerConfig.stormWaveDamage);
    }

    static boolean validContactSample(long now,long sampleTick,float sampleSeconds){
        if(sampleTick<0||sampleTick>now+1||sampleTick<=now-20||!Float.isFinite(sampleSeconds))return false;
        // A sweep lies within the tick ending at sampleTick, including the wrapped boundary.
        float offset=StormAttackMembers.elapsed(sampleSeconds,clockSeconds(sampleTick));
        return offset>=-.06f&&offset<=.01f;
    }

    public static void gatheredAttack(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket packet,IPayloadContext ctx){
        if(!(ctx.player() instanceof ServerPlayer player))return;var level=player.serverLevel();var data=level.getData(CMIAttachments.STORM_DATA.get());var rt=runtime(level);var track=rt.tracks.get(player.getUUID());
        if(!data.active||track==null||!track.active||!track.authority||!StormIdentity.of(level,data).equals(new StormIdentity(packet.dimension(),packet.epoch())))return;
        for(var w:rt.waves)if(w.id==packet.id()&&StormAttack.isMajor(w.kind)&&!w.locked&&!w.gathered){
            float now=clockSeconds(level.getGameTime());
            if(w.kind==StormAttack.DOME){acceptDomeGather(level,rt,data,w,packet);return;}
            if(StormGatherRules.elapsedTicks(now,w.start)>StormGatherRules.durationTicks(w.start,w.assemble)
                    ||packet.flows().revision()!=0||packet.completed().length!=0)return;
            HelixGatherFrame.Sample accepted=null;
            if(w.kind==StormAttack.HELIX){
                float age=StormAttackMembers.elapsed(now,w.start)-packet.sampleSec();
                if(age<-.001f||age>1||packet.sampleSec()<0||packet.referenceVersion()<=0)return;
                for(var frame:w.helixFrames)if(frame.version()==packet.referenceVersion()&&packet.sampleSec()>=frame.seconds()-.001f&&packet.sampleSec()<=frame.seconds()+HelixGatherFrame.STEP+HelixGatherFrame.EXTRAPOLATE+.001f)accepted=frame.sample(packet.sampleSec());
                if(accepted==null)return;
            }
            var ready=BitSet.valueOf(packet.ready());var eligible=BitSet.valueOf(packet.eligible());
            if(ready.length()>w.members.length||eligible.length()>w.members.length)return;
            var expectedEligible=new BitSet(w.members.length);
            for(int rank=0;rank<w.members.length;rank++)if(data.dead.get(w.members[rank])||w.completed.get(rank)){ready.clear(rank);eligible.clear(rank);}else expectedEligible.set(rank);
            // Only server-confirmed death or exit can reduce the denominator.
            if(!eligible.equals(expectedEligible))return;
            if(!StormGatherRules.valid(ready,eligible,w.members.length,now,w.start,w.assemble))return;
            if(w.kind==StormAttack.HELIX&&w.helix.template()==HelixTemplate.SPEAR&&!HelixTemplate.conesReady(ready,eligible))return;
            expectedEligible.andNot(ready);
            var point=waveReturnPoint(level,w,false);var margin=waveReturnMargin(w,false);long nowTick=level.getGameTime();
            for(int rank=expectedEligible.nextSetBit(0);rank>=0;rank=expectedEligible.nextSetBit(rank+1)){
                releaseGatherRank(rt,w,rank);
                offerOrReturn(rt,data,nowTick,w.members[rank],point,margin);
            }
            if(accepted!=null){w.lockedReference=accepted;w.referenceSample=packet.sampleSec();w.referenceVersion=packet.referenceVersion();}
            w.gathered=true;return;
        }
    }

    private static void acceptDomeGather(ServerLevel level,StormRuntime rt,AllayStormData data,Wave w,
            com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackGatheredPacket packet){
        long tick=level.getGameTime(),sampleTick=packet.sampleTick();
        int duration=DomeGatherRules.durationTicks(w.start,w.assemble);
        if(sampleTick<0||sampleTick<w.lastDomeGatherSample||sampleTick>tick+1||sampleTick<=tick-20
                ||StormGatherRules.elapsedTicks(tick,w.start)>duration+DOME_RECEIPT_GRACE)return;
        int elapsed=StormGatherRules.elapsedTicks(sampleTick,w.start);
        if(elapsed>duration)return;
        var ready=BitSet.valueOf(packet.ready());var eligible=BitSet.valueOf(packet.eligible());
        var exits=BitSet.valueOf(packet.completed());var flows=packet.flows();
        if(ready.length()>w.members.length||eligible.length()>w.members.length||exits.length()>w.members.length
                ||!flows.extendsState(w.gatherFlows)||elapsed<0&&!exits.isEmpty())return;
        w.lastDomeGatherSample=sampleTick;
        exits.andNot(w.completed);
        var exitPoint=waveReturnPoint(level,w,false);var exitMargin=waveReturnMargin(w,false);
        for(int rank=exits.nextSetBit(0);rank>=0;rank=exits.nextSetBit(rank+1)){
            releaseGatherRank(rt,w,rank);
            offerOrReturn(rt,data,tick,w.members[rank],exitPoint,exitMargin);
        }
        if(!exits.isEmpty())queueCompletion(rt,new StormAttackCompletedPacket(
                level.dimension().location(),w.epoch,w.id,exits.toLongArray()));
        if(flows.revision()!=w.gatherFlows.revision()){
            w.gatherFlows=flows;broadcastWave(level,rt,new StormWaveUpdate(w.id,w.epoch,w.seed,-1,false,w.assemble,w.gatherFlows,null));
        }
        if(elapsed<0||ready.isEmpty())return;
        var expected=new BitSet(w.members.length);
        for(int rank=0;rank<w.members.length;rank++){
            if(data.dead.get(w.members[rank])||w.completed.get(rank)){ready.clear(rank);eligible.clear(rank);}
            else expected.set(rank);
        }
        if(!eligible.equals(expected)||!StormGatherRules.ready(ready.cardinality(),expected.cardinality(),elapsed,duration))return;
        var invalid=(BitSet)ready.clone();invalid.andNot(expected);
        if(!invalid.isEmpty())return;
        expected.andNot(ready);
        for(int rank=expected.nextSetBit(0);rank>=0;rank=expected.nextSetBit(rank+1)){
            releaseGatherRank(rt,w,rank);
            offerOrReturn(rt,data,tick,w.members[rank],exitPoint,exitMargin);
        }
        w.gathered=true;
    }
    private static void releaseGatherRank(StormRuntime rt,Wave w,int rank){
        w.completed.set(rank);w.membership.clear(w.members[rank]);rt.members.release(w.id, w.members[rank]);
    }

    public static void completeAttack(com.iridium126.createmanaindustry.content.allaystorm.network.StormAttackCompletedPacket packet,IPayloadContext ctx){
        if(!(ctx.player() instanceof ServerPlayer player))return;var level=player.serverLevel();var data=level.getData(CMIAttachments.STORM_DATA.get());var rt=runtime(level);var track=rt.tracks.get(player.getUUID());
        if(!data.active||track==null||!track.active||!track.authority||!StormIdentity.of(level,data).equals(new StormIdentity(packet.dimension(),packet.epoch())))return;
        var ranks=BitSet.valueOf(packet.ranks());long[] accepted=null;
        for(var w:rt.waves)if(w.id==packet.id()&&w.epoch==packet.epoch()&&StormAttack.isMajor(w.kind)&&(w.locked||w.kind==StormAttack.DOME)){if(ranks.length()>w.members.length)return;
            ranks.andNot(w.completed);
            if (ranks.isEmpty()) return;
            var point=waveReturnPoint(level,w,true);var margin=waveReturnMargin(w,true);long nowTick=level.getGameTime();
            for(int rank=ranks.nextSetBit(0);rank>=0;rank=ranks.nextSetBit(rank+1))if(!w.completed.get(rank)){
                w.completed.set(rank);w.membership.clear(w.members[rank]);rt.members.release(w.id, w.members[rank]);
                if(w.locked)offerOrReturn(rt,data,nowTick,w.members[rank],point,margin);
                else markReturn(rt,data,nowTick,w.members[rank],point,margin);
            }
            accepted=ranks.toLongArray();break;
        }
        if (accepted == null && ranks.length() <= 64) {
            ranks.andNot(BitSet.valueOf(rt.columns.completed(packet.id())));
            if (!ranks.isEmpty() && rt.columns.complete(packet.id(), ranks, rt.members,
                    (member,point,margin) -> offerOrReturn(rt,data,level.getGameTime(),member,point,margin)))
                accepted = ranks.toLongArray();
        }
        if(accepted!=null)queueCompletion(rt,new StormAttackCompletedPacket(
                packet.dimension(),packet.epoch(),packet.id(),accepted));
    }

    private static void broadcastOuter(ServerLevel level,StormRuntime rt,com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket packet){
        for(var entry:rt.tracks.entrySet())if(entry.getValue().active){var observer=level.getServer().getPlayerList().getPlayer(entry.getKey());if(observer!=null&&observer.serverLevel()==level)PacketDistributor.sendToPlayer(observer,packet);}
    }
    public static void outerArrived(com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket packet,IPayloadContext context){
        if(packet.operation()!=2||!(context.player() instanceof ServerPlayer player))return;
        var level=player.serverLevel();var data=level.getData(CMIAttachments.STORM_DATA.get());var rt=runtime(level);var track=rt.tracks.get(player.getUUID());
        if(!data.active||track==null||!track.active||!track.authority||!StormIdentity.of(level,data).equals(new StormIdentity(packet.dimension(),packet.epoch())))return;
        var released=new java.util.ArrayList<StormOuterLoop.Flight>();long now=level.getGameTime();
        for(int i=0;i<packet.members().length;i++){
            var flight=rt.outer.arrived(packet.members()[i],packet.cycles()[i],rt.members);
            if(flight==null)continue;
            released.add(new StormOuterLoop.Flight(flight.member(),flight.cycle(),0,0,0));
            rt.returns.released(flight.member(),now,new Vec3(flight.x(),flight.y(),flight.z()),2);
        }
        if(!released.isEmpty())broadcastOuter(level,rt,com.iridium126.createmanaindustry.content.allaystorm.network.StormOuterPacket.batch(packet.dimension(),packet.epoch(),1,released));
    }

    private static void tickColumnSnapshots(ServerLevel level,StormRuntime rt,AllayStormData data,List<ServerPlayer> players){
        if(rt.columns.isEmpty()){rt.columnSnapshots.clear();return;}
        var active=new java.util.HashSet<UUID>();UUID authority=null;
        for(var player:players){active.add(player.getUUID());var track=rt.tracks.get(player.getUUID());if(track!=null&&track.authority)authority=player.getUUID();}
        var ids=new java.util.HashSet<Integer>();for(var packet:rt.columns.snapshots())ids.add(packet.id());
        rt.columnSnapshots.retain(ids,active);
        for(int id:rt.columnSnapshots.unavailable()){
            var plan=rt.columns.plan(id);var done=plan==null?null:BitSet.valueOf(rt.columns.completed(id));
            rt.columns.abort(id,rt.members,packet->{for(var player:players)PacketDistributor.sendToPlayer(player,packet);});
            if(plan!=null){
                var point=new Vec3(plan.x(),plan.y(),plan.z());long nowTick=level.getGameTime();
                for(int rank=0;rank<plan.members().length;rank++)if(!done.get(rank))
                    markReturn(rt,data,nowTick,plan.members()[rank],point,4);
            }
        }
        var remaining=new java.util.HashSet<Integer>();for(var packet:rt.columns.snapshots())remaining.add(packet.id());rt.columnSnapshots.retain(remaining,active);
        for(var request:rt.columnSnapshots.poll(level.getGameTime(),authority)){
            var source=level.getServer().getPlayerList().getPlayer(request.source());
            if(source!=null&&source.serverLevel()==level)PacketDistributor.sendToPlayer(source,new com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnSnapshotRequest(level.dimension().location(),StormIdentity.of(level,data).epoch(),request.id(),request.token(),request.source(),level.getGameTime()));
        }
    }

    public static void columnSnapshot(com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket packet,IPayloadContext context){
        if(!(context.player() instanceof ServerPlayer player))return;
        var level=player.serverLevel();var data=level.getData(CMIAttachments.STORM_DATA.get());var rt=runtime(level);var track=rt.tracks.get(player.getUUID());
        long now=level.getGameTime();
        if(!data.active||track==null||!track.active||!player.getUUID().equals(packet.source())||!packet.identity().equals(StormIdentity.of(level,data))||packet.gameTime()>now+1||now-packet.gameTime()>=20)return;
        if(Math.abs(StormAttackMembers.elapsed(packet.sampleSec(),clockSeconds(packet.gameTime())))>.1f)return;
        com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormColumnPacket column=null;
        for(var candidate:rt.columns.snapshots())if(candidate.id()==packet.id()){column=candidate;break;}
        if(column==null)return;
        var completed=BitSet.valueOf(rt.columns.completed(packet.id()));for(int rank=0;rank<64;rank++)if(data.dead.get(column.members()[rank]))completed.set(rank);
        var snapshot=packet.snapshot().completed(completed);
        var recipients=rt.columnSnapshots.accept(packet.id(),packet.token(),player.getUUID(),now);
        if(recipients.isEmpty())return;
        var relay=new com.iridium126.createmanaindustry.content.allaystorm.network.StormColumnSnapshotPacket(packet.dimension(),packet.epoch(),packet.id(),packet.token(),packet.source(),packet.gameTime(),packet.sampleSec(),snapshot);
        for(UUID recipient:recipients){var observer=level.getServer().getPlayerList().getPlayer(recipient);var observerTrack=rt.tracks.get(recipient);if(observer!=null&&observer.serverLevel()==level&&observerTrack!=null&&observerTrack.active)PacketDistributor.sendToPlayer(observer,relay);}
    }

    /** Structured attack telemetry lines for /cmi particle allaystorm status. */
    public static List<String> attackStatus(ServerLevel level) {
        var rt=runtime(level);
        var lines=new java.util.ArrayList<String>();
        lines.add("attack major : "+rt.stats);
        lines.add("attack columns : "+rt.columns.stats);
        lines.add("attack rings : "+rt.rings.active()+" active, "+rt.rings.stats);
        lines.add("attack geodes : "+rt.structures.stats);
        lines.add("attack spheres : "+rt.structures.spheres.stats);
        lines.add("trial chamber : "+rt.structures.trialStatus());
        if (rt.warehouse != null) lines.add(rt.warehouse.status());
        return lines;
    }

    // ---- command surface -------------------------------------------------------

    /**
     * Creates or updates the storm. The count argument is the INITIAL
     * population of a NEW storm (clamped by {@code ServerConfig.stormMaxCount});
     * the storm then grows on the tick clock toward that ceiling. Re-running
     * the command on an ACTIVE storm is an anchor-only retarget (clients ease
     * over): generated progress, seed, HP and deaths are preserved, because
     * the population is a growing quantity and can no longer define a
     * "population change" restart. {@code stop} + re-create resets everything.
     * The radius derives from the population ({@link AllayStormData#vortexRadius});
     * the angular velocity is never server state — clients derive it from the
     * radius and the seed's low bit.
     */
    public static void setStorm(ServerLevel level, BlockPos anchor, int count) {
        AllayStormData data = level.getData(CMIAttachments.STORM_DATA.get());
        if (data.active) {
            data.anchor = anchor.atY(ServerConfig.stormChaseY);
            level.setData(CMIAttachments.STORM_DATA.get(), data);
            StormReplication.broadcast(level, data, true);
        } else {
            int initial = Math.max(1, Math.min(ServerConfig.stormMaxCount, count));
            AllayStormData fresh = AllayStormData.create(anchor, initial,
                    level.getGameTime(), level.random.nextInt(1 << 24));
            copyInto(fresh, data);
            level.setData(CMIAttachments.STORM_DATA.get(), data);
            runtime(level).nearlyDispersedAwarded = false;
            CMIAdvancementTriggers.awardAll(level, CMIAdvancementTriggers.STORM_SUMMONED);
            if (data.count >= com.iridium126.createmanaindustry.content.allaystorm.rift.RiftRules.OPEN_COUNT)
                CMIAdvancementTriggers.awardAll(level, CMIAdvancementTriggers.STORM_OTHER_SKY);
            // already-active clients restart against the new seed immediately;
            // newly-in-range players activate through the scan below
            StormReplication.broadcast(level, data, false);
        }
        resetCenter(level, data);
    }

    /**
     * Runs the summoning ritual on behalf of a spell. Returns {@code false} when
     * the dimension already owns a storm (or a source could not be committed),
     * which leaves the caller free to treat that cast as an ordinary one.
     */
    public static boolean summonRitual(ServerLevel level, BlockPos anchor, Vec3 origin) {
        return StormSummoning.summon(level, anchor, origin) != null;
    }

    record RitualStart(AllayStormData data, List<StormMemberProxy> members, StormInteractionPackets.Ritual launch) {}

    static RitualStart prepareRitual(ServerLevel level, BlockPos anchor, List<StormSummoning.Source> converted) {
        var data = AllayStormData.create(anchor, StormSummoning.POPULATION, level.getGameTime(),
                level.random.nextInt(1 << 24));
        var identity = StormIdentity.of(level, data);
        var origins = new ArrayList<Vec3>(converted.size());
        var members = new ArrayList<StormMemberProxy>();
        for (int i = 0; i < converted.size(); i++) {
            var source = converted.get(i);
            origins.add(source.position());
            if (source.original() != null) data.originalAllays.put(i, source.original());
            if (source.state().isEmpty()) continue;
            var sample = new StormInteractionPackets.Sample(i, source.position(), Vec3.ZERO);
            var proxy = new StormMemberProxy(level, new StormInteractionSamples.Member(identity, i),
                    sample, AllayStormData.MAX_HP, false);
            proxy.load(stripBrainswept(source.state().copy()));
            proxy.setUUID(proxy.member().uuid());
            proxy.setPos(source.position());
            proxy.setDeltaMovement(Vec3.ZERO);
            float hp = Math.max(proxy.getHealth(), .01f);
            if (hp != AllayStormData.MAX_HP) data.hp.put(i, hp);
            data.spellState.put(i, proxy.spellState());
            members.add(proxy);
        }
        return new RitualStart(data, members, new StormInteractionPackets.Ritual(identity, origins));
    }

    static void startRitual(ServerLevel level, RitualStart ritual) {
        var rt = runtime(level);
        level.setData(CMIAttachments.STORM_DATA.get(), ritual.data());
        rt.ritual = ritual.launch();
        rt.growthAcc = 0;
        rt.nearlyDispersedAwarded = false;
        for (var member : ritual.members()) {
            rt.spellMembers.put(member.member().index(), member);
            syncTraits(level, member);
        }
        CMIAdvancementTriggers.awardAll(level, CMIAdvancementTriggers.STORM_SUMMONED);
        if (ritual.data().count >= com.iridium126.createmanaindustry.content.allaystorm.rift.RiftRules.OPEN_COUNT)
            CMIAdvancementTriggers.awardAll(level, CMIAdvancementTriggers.STORM_OTHER_SKY);
        resetCenter(level, ritual.data());
    }

    private static void resetCenter(ServerLevel level, AllayStormData data) {
        StormRuntime rt = runtime(level);
        rt.interactions.reset(StormIdentity.of(level, data));
        // re-seed the continuous center from the (just re-pinned) anchor —
        // both the create and update paths land here
        rt.chaseX = data.anchor.getX() + 0.5;
        rt.chaseZ = data.anchor.getZ() + 0.5;
        rt.chaseVX = 0.0;
        rt.chaseVZ = 0.0;
        rt.navigation.reset();
        rt.centerTimer = CENTER_INTERVAL_TICKS; // broadcast on the first tick
        rt.scanCounter = SCAN_INTERVAL_TICKS; // force an immediate scan
        StormReplication.scan(level, rt, data);
    }

    private static void disperse(ServerLevel level, StormRuntime rt, AllayStormData data) {
        long now = level.getGameTime();
        if (rt.disperseAt == Long.MIN_VALUE) {
            rt.disperseAt = now + 24;
            CMIAdvancementTriggers.awardAll(level, CMIAdvancementTriggers.STORM_DISPERSED);
        }
        boolean waiting = false;
        for (int i = data.dead.nextClearBit(0); i < data.count; i = data.dead.nextClearBit(i + 1)) {
            var sample = rt.interactions.get(null, i, now);
            if (sample != null) rt.dispersalPositions.put(i, sample.position());
            if (rt.dispersalPositions.containsKey(i)) continue;
            rt.interactions.demand(null, i, StormInteractionSamples.EXACT);
            waiting = true;
        }
        if (waiting && now < rt.disperseAt) {
            rt.interactions.dispatch(now, (id, request) -> {
                var player = level.getServer().getPlayerList().getPlayer(id);
                if (player != null && player.serverLevel() == level) PacketDistributor.sendToPlayer(player, request);
            });
            return;
        }
        var identity = StormIdentity.of(level, data);
        var center = Double.isFinite(rt.chaseX) && Double.isFinite(rt.chaseZ)
                ? new Vec3(rt.chaseX, data.anchor.getY(), rt.chaseZ) : Vec3.atBottomCenterOf(data.anchor);
        var storage = StormMaterialization.get(level);
        for (int i = data.dead.nextClearBit(0); i < data.count; i = data.dead.nextClearBit(i + 1)) {
            var member = new StormInteractionSamples.Member(identity, i).uuid();
            var saved = data.spellState.get(i);
            // Spawned members have no captured state at all; only converted ones can carry the flag.
            var state = saved == null ? new net.minecraft.nbt.CompoundTag() : stripBrainswept(saved.copy());
            state.putFloat("Health", data.hpOf(i));
            var position = rt.dispersalPositions.getOrDefault(i, center);
            dropCargo(level, rt.warehouse(data), i, position);
            storage.enqueue(member, new StormMaterialization.Pending(
                    data.originalAllays.getOrDefault(i, member), position, center, state));
        }
        stopStorm(level);
        storage.tick(level);
    }

    /** Ends the storm: clients disperse and forget; persisted state clears. */
    public static void stopStorm(ServerLevel level) {
        com.iridium126.createmanaindustry.content.allaystorm.rift.StormRiftServer.stop(level);
        AllayStormData data = level.getData(CMIAttachments.STORM_DATA.get());
        StormIdentity identity = StormIdentity.of(level, data);
        if (data.active || !data.dead.isEmpty() || !data.hp.isEmpty()) {
            data.active = false;
            data.dead.clear();
            data.paused.clear();
            data.hp.clear();
            data.spellState.clear();
            data.originalAllays.clear();
            level.setData(CMIAttachments.STORM_DATA.get(), data);
        }
        StormRuntime rt = runtime(level);
        rt.warehouse(data).close();
        rt.warehouse = null;
        rt.structures.stopStorm(identity, rt.members, frame -> StormReplication.broadcastFormation(level, frame));
        rt.relay.clear();
        rt.interactions.reset(null);
        rt.ritual = null;
        rt.nearlyDispersedAwarded = false;
        rt.disperseAt = Long.MIN_VALUE;
        rt.dispersalPositions.clear();
        rt.spellMembers.clear();
        rt.memberTraits.clear();
        rt.recentRestores.clear();
        rt.navigation.reset();
        rt.terrain.clear();
        rt.clearAttacks();
        for (var entry : rt.tracks.entrySet()) {
            Track t = entry.getValue();
            if (!t.active)
                continue;
            t.active = false;t.melee.release();t.formationDelivery.clear();
            t.authority = false;
            ServerPlayer player = rt.level.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player != null && player.serverLevel() == rt.level)
                PacketDistributor.sendToPlayer(player, ClientboundStormStatePacket.STOP(identity));
        }
    }


    private static void copyInto(AllayStormData src, AllayStormData dst) {
        dst.active = src.active;
        dst.anchor = src.anchor;
        dst.count = src.count;
        dst.stormSeed = src.stormSeed;
        dst.creationRadius = src.creationRadius;
        dst.finalRadius = src.finalRadius;
        dst.finalCount = src.finalCount;
        dst.growthPerSecond = src.growthPerSecond;
        dst.createdAtGameTime = src.createdAtGameTime;
        dst.phaseStartOverride = src.phaseStartOverride;
        dst.riftOpenedAt=src.riftOpenedAt;
        dst.dead.clear();
        dst.paused.clear();
        dst.hp.clear();
        dst.spellState.clear();
        dst.originalAllays.clear();
    }

    static StormRuntime runtime(ServerLevel level) {
        return RUNTIMES.computeIfAbsent(level.dimension(), k -> new StormRuntime(level));
    }
}
