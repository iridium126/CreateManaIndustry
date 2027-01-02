package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Kind;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionCombat;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionHit;
import com.iridium126.createmanaindustry.compat.trickster.partition.PartitionManager;
import com.iridium126.createmanaindustry.content.allaystorm.network.ClientboundStormRingPacket.Shot;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import static com.iridium126.createmanaindustry.content.allaystorm.StormRingGeometry.*;

/** Server-side progression of the same finite ray sent to the effect emitter. */
final class StormRingBeam {
    final Shot shot;
    private final Vec3 origin, axis;
    private final BlockHitResult block;
    private final PartitionHit partition;
    private final double range, damageRange;
    private final boolean drill;
    private final HashSet<UUID> hitPlayers = new HashSet<>();
    private double head = -1e-6;
    private boolean impacted;

    StormRingBeam(ServerLevel level, Vec3 origin, Vec3 axis, long start) {
        this(level, origin, axis, start, false);
    }

    StormRingBeam(ServerLevel level, Vec3 origin, Vec3 axis, long start, boolean drill) {
        this(level, origin, axis, start, drill, LongSet.of());
    }

    StormRingBeam(ServerLevel level, Vec3 origin, Vec3 axis, long start, boolean drill,
                  LongSet cargo) {
        this.origin = origin;
        this.axis = axis;
        this.drill = drill;
        Vec3 end = origin.add(axis.scale(BEAM_RANGE));
        var view = new StormRingNavigation.Terrain(level);
        var hit = StormRingNavigation.hit(view, origin, end, cargo);
        BlockHitResult terrain = hit.getType() == HitResult.Type.BLOCK ? hit : null;
        double terrainDistance = terrain == null ? BEAM_RANGE
                : Math.clamp(hit.getLocation().subtract(origin).dot(axis), 0, BEAM_RANGE);
        var barrier = PartitionManager.firstHit(level, origin, end);
        partition = barrier != null && barrier.fraction() * BEAM_RANGE <= terrainDistance + 1e-7 ? barrier : null;
        block = partition == null ? terrain : null;
        range = partition == null ? terrainDistance : barrier.fraction() * BEAM_RANGE;
        // Cutting through cargo must not extend player damage behind solid cover.
        damageRange = cargo.isEmpty() ? range : Math.min(range,
                origin.distanceTo(StormRingNavigation.hit(view, origin, end).getLocation()));
        shot = new Shot(start, (float) range, partition != null ? partition.normal() : block == null ? null : block.getDirection());
    }

    boolean advance(ServerLevel level, long now, List<BlockPos> removed) {
        return advance(level, now, hit -> removed.addAll(StormBlast.explodeBeam(level, hit)));
    }

    boolean advance(ServerLevel level, long now, Consumer<BlockHitResult> blast) {
        double age = (now - shot.tick()) / 20.0;
        double next = Math.min(range, age * BEAM_SPEED);
        if (next > head) {
            if (partition == null || next > 0) {
                double end = partition != null && next == range ? Math.max(0, range - 1e-6) : next;
                end = Math.min(end, damageRange);
                if (end >= head)
                    damagePlayers(level, origin.add(axis.scale(Math.max(0, head))), origin.add(axis.scale(end)), hitPlayers);
            }
            head = next;
        }
        if (!impacted && head >= range) {
            impacted = true;
            if (partition != null) {
                PartitionCombat.impact(level, partition, Kind.BEAM);
            } else if (block != null) {
                if (drill) {
                    blast.accept(block);
                } else {
                    var pos = block.getBlockPos();
                    var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                    if (chunk != null) {
                        var shape = chunk.getBlockState(pos).getCollisionShape(level, pos);
                        var hit = shape.clip(origin, block.getLocation().add(axis.scale(.001)), pos);
                        if (hit != null) blast.accept(hit);
                    }
                }
            }
        }
        return age < range / BEAM_SPEED + HOLD + FADE;
    }

    static void damagePlayers(ServerLevel level, Vec3 from, Vec3 to, HashSet<UUID> hitPlayers) {
        if (ServerConfig.stormRingBeamDamage <= 0) return;
        for (ServerPlayer player : level.getEntitiesOfClass(ServerPlayer.class, new AABB(from, to).inflate(.001),
                p -> p.isAlive() && !p.isSpectator())) {
            var box = player.getBoundingBox();
            if ((box.contains(from) || box.clip(from, to).isPresent()) && hitPlayers.add(player.getUUID())) {
                player.hurt(level.damageSources().magic(), (float) ServerConfig.stormRingBeamDamage);
            }
        }
    }
}
